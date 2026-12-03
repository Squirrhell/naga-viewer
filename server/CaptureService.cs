using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using Vortice.Direct3D;
using Vortice.Direct3D11;
using Vortice.DXGI;
using MapFlags = Vortice.Direct3D11.MapFlags;

namespace ViewerMvp.Server;

/// <summary>
/// Capture l'écran sélectionné avec la Desktop Duplication API (DXGI),
/// encode en JPEG et publie dans le FrameHub. Ne travaille que s'il y a au moins un viewer.
/// </summary>
public sealed class CaptureService : BackgroundService
{
    private readonly FrameHub _hub;
    private readonly StreamOptions _opt;
    private readonly DisplaySelection _displaySelection;
    private readonly ILogger<CaptureService> _log;

    private ID3D11Device? _device;
    private ID3D11DeviceContext? _ctx;
    private IDXGIOutputDuplication? _dup;
    private ID3D11Texture2D? _staging;
    private int _w, _h;
    private string? _activeDeviceName;

    private readonly ImageCodecInfo _jpeg =
        ImageCodecInfo.GetImageEncoders().First(e => e.MimeType == "image/jpeg");
    private readonly MemoryStream _ms = new();

    public CaptureService(
        FrameHub hub,
        StreamOptions opt,
        DisplaySelection displaySelection,
        ILogger<CaptureService> log)
    {
        _hub = hub;
        _opt = opt;
        _displaySelection = displaySelection;
        _log = log;
    }

    protected override Task ExecuteAsync(CancellationToken stoppingToken) =>
        Task.Factory.StartNew(() => Run(stoppingToken), stoppingToken,
            TaskCreationOptions.LongRunning, TaskScheduler.Default);

    private void Run(CancellationToken ct)
    {
        var clock = Stopwatch.StartNew();
        var lastEncode = TimeSpan.Zero;
        bool dirty = false, wasIdle = true;

        while (!ct.IsCancellationRequested)
        {
            try
            {
                if (_hub.Viewers == 0)
                {
                    wasIdle = true;
                    if (ct.WaitHandle.WaitOne(100)) break;
                    continue;
                }

                var interval = TimeSpan.FromSeconds(1.0 / Math.Max(1, _opt.Fps));
                var selectedDeviceName = _displaySelection.DeviceName;
                if (!string.Equals(_activeDeviceName, selectedDeviceName, StringComparison.OrdinalIgnoreCase))
                {
                    if (_dup != null) DisposeDuplication();
                    _hub.Clear();
                    dirty = true;
                }

                if (_dup == null) InitDuplication(selectedDeviceName);
                if (wasIdle) { dirty = true; wasIdle = false; } // forcer une image pour le nouveau viewer

                var timeoutMs = (uint)Math.Clamp(interval.TotalMilliseconds, 1, 100);
                var hr = _dup!.AcquireNextFrame(timeoutMs,
                    out OutduplFrameInfo info, out IDXGIResource? res);

                if (hr.Success)
                {
                    using (res)
                    {
                        // LastPresentTime == 0 : seul le curseur a bougé, pas d'image nouvelle
                        if (info.LastPresentTime != 0)
                        {
                            using var tex = res!.QueryInterface<ID3D11Texture2D>();
                            _ctx!.CopyResource(_staging!, tex);
                            dirty = true;
                        }
                    }
                    _dup.ReleaseFrame();
                }
                else if (hr == Vortice.DXGI.ResultCode.WaitTimeout)
                {
                    // rien de nouveau
                }
                else if (hr == Vortice.DXGI.ResultCode.AccessLost)
                {
                    _log.LogWarning("Accès perdu (changement de résolution, UAC, verrouillage...). Réinitialisation.");
                    DisposeDuplication();
                    if (ct.WaitHandle.WaitOne(50)) break;
                    continue;
                }
                else
                {
                    hr.CheckError();
                }

                if (ct.IsCancellationRequested) break;

                if (dirty && clock.Elapsed - lastEncode >= interval)
                {
                    _hub.Publish(EncodeFromStaging());
                    dirty = false;
                    lastEncode = clock.Elapsed;
                }
            }
            catch (Exception ex)
            {
                _log.LogError(ex, "Erreur de capture, nouvelle tentative dans 1 s");
                DisposeDuplication();
                if (ct.WaitHandle.WaitOne(1000)) break;
            }
        }

        DisposeDuplication();
    }

    private void InitDuplication(string selectedDeviceName)
    {
        DisposeDuplication();

        DXGI.CreateDXGIFactory1<IDXGIFactory1>(out var factory).CheckError();
        using (factory)
        {
            for (uint a = 0; factory!.EnumAdapters1(a, out IDXGIAdapter1? adapter).Success; a++)
            {
                using (adapter)
                {
                    for (uint o = 0; adapter!.EnumOutputs(o, out IDXGIOutput? output).Success; o++)
                    {
                        using (output)
                        {
                            var description = output!.Description;
                            if (!string.IsNullOrWhiteSpace(selectedDeviceName) &&
                                !string.Equals(description.DeviceName, selectedDeviceName, StringComparison.OrdinalIgnoreCase))
                                continue;

                            D3D11.D3D11CreateDevice(adapter, DriverType.Unknown,
                                DeviceCreationFlags.BgraSupport,
                                new[] { FeatureLevel.Level_11_0 },
                                out _device, out _ctx).CheckError();

                            using var output1 = output.QueryInterface<IDXGIOutput1>();
                            var rc = output1.Description.DesktopCoordinates;
                            _w = rc.Right - rc.Left;
                            _h = rc.Bottom - rc.Top;
                            _dup = output1.DuplicateOutput(_device);

                            _staging = _device!.CreateTexture2D(new Texture2DDescription
                            {
                                Width = (uint)_w,
                                Height = (uint)_h,
                                MipLevels = 1,
                                ArraySize = 1,
                                Format = Format.B8G8R8A8_UNorm,
                                SampleDescription = new SampleDescription(1, 0),
                                Usage = ResourceUsage.Staging,
                                BindFlags = BindFlags.None,
                                CPUAccessFlags = CpuAccessFlags.Read,
                                MiscFlags = ResourceOptionFlags.None
                            });

                            _log.LogInformation("Capture initialisée : {W}x{H} ({Device})",
                                _w, _h, description.DeviceName);
                            _activeDeviceName = selectedDeviceName;
                            return;
                        }
                    }
                }
            }
        }

        throw new InvalidOperationException(string.IsNullOrWhiteSpace(selectedDeviceName)
            ? "Aucun écran capturable trouvé."
            : $"L'écran sélectionné « {selectedDeviceName} » n'est plus disponible.");
    }

    private void DisposeDuplication()
    {
        _staging?.Dispose(); _staging = null;
        _dup?.Dispose(); _dup = null;
        _ctx?.Dispose(); _ctx = null;
        _device?.Dispose(); _device = null;
        _activeDeviceName = null;
    }

    private byte[] EncodeFromStaging()
    {
        var map = _ctx!.Map(_staging!, 0, MapMode.Read, MapFlags.None);
        try
        {
            using var src = new Bitmap(_w, _h, (int)map.RowPitch,
                PixelFormat.Format32bppRgb, map.DataPointer);

            Bitmap toSave = src;
            Bitmap? scaled = null;

            if (_opt.MaxWidth > 0 && _w > _opt.MaxWidth)
            {
                int dw = _opt.MaxWidth;
                int dh = (int)((long)_h * dw / _w) & ~1;
                scaled = new Bitmap(dw, dh, PixelFormat.Format24bppRgb);
                using (var g = Graphics.FromImage(scaled))
                {
                    g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
                    g.PixelOffsetMode = PixelOffsetMode.HighSpeed;
                    g.DrawImage(src, 0, 0, dw, dh);
                }
                toSave = scaled;
            }

            _ms.SetLength(0);
            using var ep = new EncoderParameters(1);
            ep.Param[0] = new EncoderParameter(Encoder.Quality, (long)Math.Clamp(_opt.Quality, 1, 100));
            toSave.Save(_ms, _jpeg, ep);
            scaled?.Dispose();
            return _ms.ToArray();
        }
        finally
        {
            _ctx.Unmap(_staging!, 0);
        }
    }

    public override void Dispose()
    {
        DisposeDuplication();
        base.Dispose();
    }
}
