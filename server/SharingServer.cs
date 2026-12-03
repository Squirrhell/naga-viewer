using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using Makaretu.Dns;

namespace ViewerMvp.Server;

internal sealed class SharingServer : IAsyncDisposable
{
    private readonly string[] _args;
    private readonly StreamOptions _options;
    private readonly DisplaySelection _displaySelection;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private WebApplication? _app;
    private CancellationTokenSource? _stopStreams;
    private MulticastService? _multicast;
    private ServiceDiscovery? _serviceDiscovery;
    private ServiceProfile? _serviceProfile;
    private X509Certificate2? _certificate;

    public SharingServer(string[] args, StreamOptions options)
    {
        _args = args;
        _options = options;
        _displaySelection = new DisplaySelection(options.OutputDeviceName);
    }

    public bool IsRunning => _app is not null;
    public string? DiscoveryError { get; private set; }
    public string? CertificateFingerprint { get; private set; }

    public void SelectDisplay(string deviceName)
    {
        _displaySelection.DeviceName = deviceName;
        _app?.Services.GetService<FrameHub>()?.Clear();
    }

    public async Task StartAsync(CancellationToken cancellationToken = default)
    {
        await _gate.WaitAsync(cancellationToken);
        try
        {
            if (_app is not null) return;

            var certificate = ServerCertificateProvider.GetOrCreate();
            var stopStreams = new CancellationTokenSource();
            WebApplication? app = null;
            try
            {
                app = BuildApplication(_args, _options, _displaySelection, certificate, stopStreams.Token);
                await app.StartAsync(cancellationToken);
            }
            catch
            {
                stopStreams.Cancel();
                try
                {
                    if (app is not null) await app.DisposeAsync();
                }
                finally
                {
                    stopStreams.Dispose();
                    certificate.Dispose();
                }
                throw;
            }

            _app = app ?? throw new InvalidOperationException("Le serveur HTTPS n'a pas été créé.");
            _stopStreams = stopStreams;
            _certificate = certificate;
            CertificateFingerprint = ServerCertificateProvider.GetSha256Fingerprint(certificate);
            StartDiscovery();
        }
        finally
        {
            _gate.Release();
        }
    }

    public async Task StopAsync(CancellationToken cancellationToken = default)
    {
        await _gate.WaitAsync(cancellationToken);
        try
        {
            if (_app is null) return;

            var app = _app;
            var stopStreams = _stopStreams;
            var certificate = _certificate;
            _app = null;
            _stopStreams = null;
            _certificate = null;
            CertificateFingerprint = null;
            try
            {
                stopStreams?.Cancel();
                StopDiscovery();
                await app.StopAsync(cancellationToken);
            }
            finally
            {
                try
                {
                    await app.DisposeAsync();
                }
                finally
                {
                    try
                    {
                        stopStreams?.Dispose();
                    }
                    finally
                    {
                        certificate?.Dispose();
                    }
                }
            }
        }
        finally
        {
            _gate.Release();
        }
    }

    private void StartDiscovery()
    {
        DiscoveryError = null;
        MulticastService? multicast = null;
        ServiceDiscovery? discovery = null;
        try
        {
            multicast = new MulticastService();
            discovery = new ServiceDiscovery(multicast);
            var machineName = string.Concat(Environment.MachineName.Select(character =>
                char.IsLetterOrDigit(character) || character == '-' ? character : '-'));
            var addresses = GetLocalIpv4Addresses();
            if (addresses.Length == 0)
                throw new InvalidOperationException("Aucune adresse IPv4 active pour annoncer le serveur en mDNS.");
            var profile = new ServiceProfile(
                new DomainName($"Naga-Viewer-{machineName}"),
                new DomainName("_naga-viewer._tcp"),
                checked((ushort)_options.Port),
                addresses);
            profile.AddProperty("protocol", "mjpeg");
            profile.AddProperty("scheme", "https");

            multicast.Start();
            discovery.Advertise(profile);
            _multicast = multicast;
            _serviceDiscovery = discovery;
            _serviceProfile = profile;
        }
        catch (Exception ex)
        {
            var errors = new List<string> { ex.Message };
            try
            {
                discovery?.Dispose();
            }
            catch (Exception cleanupException)
            {
                errors.Add(cleanupException.Message);
            }
            try
            {
                multicast?.Dispose();
            }
            catch (Exception cleanupException)
            {
                errors.Add(cleanupException.Message);
            }
            DiscoveryError = string.Join(Environment.NewLine, errors);
        }
    }

    private void StopDiscovery()
    {
        var multicast = _multicast;
        var discovery = _serviceDiscovery;
        var profile = _serviceProfile;
        _multicast = null;
        _serviceDiscovery = null;
        _serviceProfile = null;

        if (discovery is null && multicast is null) return;
        var errors = new List<string>();
        try
        {
            if (profile is not null) discovery?.Unadvertise(profile);
        }
        catch (Exception ex)
        {
            errors.Add(ex.Message);
        }
        finally
        {
            try
            {
                discovery?.Dispose();
            }
            catch (Exception ex)
            {
                errors.Add(ex.Message);
            }
            finally
            {
                try
                {
                    multicast?.Stop();
                }
                catch (Exception ex)
                {
                    errors.Add(ex.Message);
                }
                finally
                {
                    try
                    {
                        multicast?.Dispose();
                    }
                    catch (Exception ex)
                    {
                        errors.Add(ex.Message);
                    }
                }
            }
        }
        if (errors.Count > 0) DiscoveryError = string.Join(Environment.NewLine, errors);
    }

    public static IReadOnlyList<string> GetViewerUrls(StreamOptions options)
    {
        return GetLocalIpv4Addresses()
            .Select(address => $"https://{address}:{options.Port}/?pin={options.Pin}")
            .ToArray();
    }

    internal static IPAddress[] GetLocalIpv4Addresses()
    {
        var addresses = new List<IPAddress>();
        foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up ||
                adapter.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

            foreach (var unicast in adapter.GetIPProperties().UnicastAddresses)
            {
                var address = unicast.Address;
                if (address.AddressFamily != AddressFamily.InterNetwork || IPAddress.IsLoopback(address)) continue;
                addresses.Add(address);
            }
        }
        return addresses.Distinct().ToArray();
    }

    private static WebApplication BuildApplication(
        string[] args,
        StreamOptions options,
        DisplaySelection displaySelection,
        X509Certificate2 certificate,
        CancellationToken stopStreams)
    {
        var builder = WebApplication.CreateBuilder(new WebApplicationOptions
        {
            Args = args,
            ContentRootPath = AppContext.BaseDirectory
        });
        builder.Services.AddSingleton(options);
        builder.Services.AddSingleton(displaySelection);
        builder.Services.AddSingleton<FrameHub>();
        builder.Services.AddHostedService<CaptureService>();
        builder.WebHost.ConfigureKestrel(serverOptions =>
            serverOptions.ListenAnyIP(options.Port, listenOptions => listenOptions.UseHttps(certificate)));

        var app = builder.Build();
        app.Use(async (ctx, next) =>
        {
            var given = ctx.Request.Query["pin"].ToString();
            var ok = CryptographicOperations.FixedTimeEquals(
                Encoding.UTF8.GetBytes(given), Encoding.UTF8.GetBytes(options.Pin));
            if (!ok)
            {
                ctx.Response.StatusCode = StatusCodes.Status401Unauthorized;
                await ctx.Response.WriteAsync("PIN requis : ajoutez ?pin=XXXXXX à l'adresse.");
                return;
            }
            await next();
        });

        const string viewerHtml = """
            <!doctype html>
            <html><head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <title>Naga-Viewer</title>
            <style>
              html,body{margin:0;height:100%;background:#000}
              img{width:100%;height:100%;object-fit:contain;display:block}
            </style></head>
            <body>
            <img id="v" alt="">
            <script>
              const pin = new URLSearchParams(location.search).get('pin') || '';
              const img = document.getElementById('v');
              function start(){ img.src = '/stream?pin=' + encodeURIComponent(pin) + '&t=' + Date.now(); }
              img.onerror = () => setTimeout(start, 1000);
              img.onclick = () => {
                if (document.fullscreenElement) document.exitFullscreen();
                else document.documentElement.requestFullscreen?.();
              };
              start();
            </script>
            </body></html>
            """;

        app.MapGet("/", () => Results.Content(viewerHtml, "text/html; charset=utf-8"));
        app.MapGet("/stream", async (HttpContext ctx, FrameHub hub) =>
        {
            ctx.Response.ContentType = "multipart/x-mixed-replace; boundary=frame";
            ctx.Response.Headers.CacheControl = "no-cache, no-store";
            using var streamCts = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted, stopStreams);
            var ct = streamCts.Token;

            hub.AddViewer();
            try
            {
                long seq = -1;
                while (!ct.IsCancellationRequested)
                {
                    var (frame, sequence) = await hub.WaitNextAsync(seq, ct);
                    seq = sequence;
                    var head = Encoding.ASCII.GetBytes(
                        $"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: {frame.Length}\r\n\r\n");
                    await ctx.Response.Body.WriteAsync(head, ct);
                    await ctx.Response.Body.WriteAsync(frame, ct);
                    await ctx.Response.Body.WriteAsync("\r\n"u8.ToArray(), ct);
                    await ctx.Response.Body.FlushAsync(ct);
                }
            }
            catch (OperationCanceledException) { }
            finally
            {
                hub.RemoveViewer();
            }
        });

        app.MapGet("/frame.jpg", async (HttpContext ctx, FrameHub hub) =>
        {
            using var streamCts = CancellationTokenSource.CreateLinkedTokenSource(ctx.RequestAborted, stopStreams);
            var ct = streamCts.Token;
            hub.AddViewer();
            try
            {
                var (frame, _) = await hub.WaitNextAsync(-1, ct);
                return Results.File(frame, "image/jpeg");
            }
            finally
            {
                hub.RemoveViewer();
            }
        });

        return app;
    }

    public async ValueTask DisposeAsync()
    {
        await StopAsync();
        _gate.Dispose();
    }
}
