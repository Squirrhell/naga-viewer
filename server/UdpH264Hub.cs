using System.Collections.Concurrent;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace ViewerMvp.Server;

public sealed class UdpH264Hub : IAsyncDisposable
{
    private readonly StreamOptions _options;
    private readonly FrameHub _frameHub;
    private readonly ILogger<UdpH264Hub> _log;
    private readonly ConcurrentDictionary<string, ClientSession> _sessions = new();
    private readonly object _encoderLock = new();
    private UdpClient? _udp;
    private Process? _encoder;
    private CancellationTokenSource? _cts;
    private Task? _receiveTask;
    private Task? _pruneTask;
    private bool _started;
    private uint _sequence;
    private long _sentNalCount;

    public UdpH264Hub(
        StreamOptions options,
        FrameHub frameHub,
        ILogger<UdpH264Hub> log)
    {
        _options = options;
        _frameHub = frameHub;
        _log = log;
    }

    public int Port => _options.Port + 1;

    public string CreateSession()
    {
        var token = RandomNumberGenerator.GetBytes(16);
        var tokenHex = Convert.ToHexString(token);
        _sessions.TryAdd(tokenHex, new ClientSession(token));
        return tokenHex;
    }

    public void Start()
    {
        if (_started) return;
        _cts = new CancellationTokenSource();
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, Port));
        _receiveTask = ReceiveAsync(_cts.Token);
        _pruneTask = PruneAsync(_cts.Token);
        _started = true;
    }

    public void RestartEncoder()
    {
        lock (_encoderLock)
        {
            StopEncoder();
        }
    }

    public void WriteFrame(byte[] rawFrame, int width, int height)
    {
        if (_sessions.IsEmpty) return;
        lock (_encoderLock)
        {
            if (_encoder is not null &&
                (_encoder.HasExited || _encoderWidth != width || _encoderHeight != height))
                StopEncoder();
            if (_encoder is null)
                StartEncoder(width, height);
            try
            {
                _encoder?.StandardInput.BaseStream.Write(rawFrame, 0, rawFrame.Length);
                _encoder?.StandardInput.BaseStream.Flush();
            }
            catch (Exception exception)
            {
                _log.LogError(exception, "Impossible d'envoyer une image à FFmpeg; redémarrage de l'encodeur.");
                StopEncoder();
            }
        }
    }

    private int _encoderWidth;
    private int _encoderHeight;

    private void StartEncoder(int width, int height)
    {
        var ffmpeg = Path.Combine(AppContext.BaseDirectory, "ffmpeg", "ffmpeg.exe");
        if (!File.Exists(ffmpeg)) ffmpeg = "ffmpeg";

        var startInfo = new ProcessStartInfo
        {
            FileName = ffmpeg,
            UseShellExecute = false,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            CreateNoWindow = true
        };
        var quality = Math.Clamp(_options.Quality, 1, 100);
        var crf = 32 - (int)Math.Round((quality - 1) * 16.0 / 99);
        foreach (var argument in new[]
        {
            "-hide_banner", "-loglevel", "warning",
            "-f", "rawvideo", "-pixel_format", "bgr24",
            "-video_size", $"{width}x{height}", "-framerate", _options.Fps.ToString(),
            "-i", "pipe:0",
            "-an", "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
            "-crf", crf.ToString(),
            "-pix_fmt", "yuv420p", "-g", _options.Fps.ToString(),
            "-keyint_min", _options.Fps.ToString(),
            "-profile:v", "baseline", "-level", "4.0",
            "-x264-params", "repeat-headers=1:aud=1",
            "-flush_packets", "1", "-f", "h264", "pipe:1"
        })
            startInfo.ArgumentList.Add(argument);

        _encoder = Process.Start(startInfo);
        if (_encoder is null) throw new InvalidOperationException("Impossible de démarrer FFmpeg.");
        _encoderWidth = width;
        _encoderHeight = height;

        _log.LogInformation("Encodeur H.264 démarré avec FFmpeg ({EncoderPath}).", ffmpeg);
        _ = ReadEncoderOutputAsync(_encoder, _cts?.Token ?? CancellationToken.None);
        _ = ReadEncoderErrorsAsync(_encoder);
    }

    private async Task ReadEncoderOutputAsync(Process process, CancellationToken ct)
    {
        await using var output = process.StandardOutput.BaseStream;
        var buffer = new byte[65536];
        var pending = new MemoryStream();
        using var accessUnit = new MemoryStream();
        try
        {
            while (!ct.IsCancellationRequested)
            {
                int count;
                try
                {
                    count = await output.ReadAsync(buffer, ct);
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                if (count == 0) break;
                pending.Write(buffer, 0, count);

                var bytes = pending.ToArray();
                var nalStart = FindNextStartCode(bytes, 0);
                if (nalStart < 0) continue;

                var currentStart = nalStart;
                var currentCodeLength = StartCodeLength(bytes, currentStart);
                var nextStart = FindNextStartCode(bytes, currentStart + currentCodeLength);
                while (nextStart >= 0)
                {
                    var nal = bytes.AsSpan(currentStart + currentCodeLength, nextStart - currentStart - currentCodeLength).ToArray();
                    AppendNalToAccessUnit(accessUnit, nal);
                    currentStart = nextStart;
                    currentCodeLength = StartCodeLength(bytes, currentStart);
                    nextStart = FindNextStartCode(bytes, currentStart + currentCodeLength);
                }

                var remaining = bytes.AsSpan(currentStart).ToArray();
                pending.SetLength(0);
                pending.Write(remaining, 0, remaining.Length);
            }
            if (accessUnit.Length > 0)
                BroadcastAccessUnit(accessUnit.ToArray());
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            _log.LogError(exception, "Erreur de lecture du flux H.264 encodé.");
        }
    }

    private async Task ReadEncoderErrorsAsync(Process process)
    {
        var error = await process.StandardError.ReadToEndAsync();
        if (!string.IsNullOrWhiteSpace(error))
            _log.LogWarning("FFmpeg : {EncoderError}", error.Trim());
    }

    private void AppendNalToAccessUnit(MemoryStream accessUnit, byte[] nal)
    {
        if (nal.Length == 0) return;
        var nalType = nal[0] & 0x1f;
        if (nalType == 9 && accessUnit.Length > 0)
        {
            BroadcastAccessUnit(accessUnit.ToArray());
            accessUnit.SetLength(0);
        }

        accessUnit.Write([0, 0, 0, 1]);
        accessUnit.Write(nal);
    }

    private void BroadcastAccessUnit(byte[] accessUnit)
    {
        if (accessUnit.Length == 0 || _udp is null) return;
        var nalCount = Interlocked.Increment(ref _sentNalCount);
        if (nalCount == 1)
            _log.LogInformation("Première image H.264 encodée reçue ({NalBytes} octets).", accessUnit.Length);
        var sequence = ++_sequence;
        const int payloadSize = 1200;
        var totalParts = checked((ushort)((accessUnit.Length + payloadSize - 1) / payloadSize));
        for (ushort part = 0; part < totalParts; part++)
        {
            var offset = part * payloadSize;
            var length = Math.Min(payloadSize, accessUnit.Length - offset);
            var datagram = new byte[13 + length];
            Encoding.ASCII.GetBytes("NAVA").CopyTo(datagram, 0);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32LittleEndian(datagram.AsSpan(4, 4), sequence);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt16LittleEndian(datagram.AsSpan(8, 2), part);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt16LittleEndian(datagram.AsSpan(10, 2), totalParts);
            datagram[12] = 0;
            accessUnit.AsSpan(offset, length).CopyTo(datagram.AsSpan(13));

            foreach (var session in _sessions.Values)
            {
                if (session.ClientEndpoint is not null)
                    _udp.Send(datagram, datagram.Length, session.ClientEndpoint);
            }
        }
    }

    private async Task ReceiveAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            UdpReceiveResult result;
            try
            {
                result = await _udp!.ReceiveAsync(ct);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            if (result.Buffer.Length < 17) continue;
            var kind = result.Buffer[0];
            var tokenHex = Convert.ToHexString(result.Buffer.AsSpan(1, 16));
            if (!_sessions.TryGetValue(tokenHex, out var session)) continue;
            if (kind == 1)
            {
                if (!session.Joined)
                {
                    session.Joined = true;
                    _frameHub.AddViewer();
                    _log.LogInformation("Client vidéo UDP connecté depuis {ClientEndpoint}.", result.RemoteEndPoint);
                }
                session.ClientEndpoint = result.RemoteEndPoint;
            }
            if (kind == 3)
            {
                if (session.Joined)
                    _frameHub.RemoveViewer();
                _sessions.TryRemove(tokenHex, out _);
                continue;
            }
            if (kind is 1 or 2)
                session.LastSeen = Environment.TickCount64;
        }
    }

    private async Task PruneAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            await Task.Delay(500, ct);
            foreach (var pair in _sessions)
            {
                if (Environment.TickCount64 - pair.Value.LastSeen > 3000 &&
                    pair.Value.LastSeen != 0)
                {
                    if (pair.Value.Joined)
                        _frameHub.RemoveViewer();
                    _sessions.TryRemove(pair.Key, out _);
                }
            }
        }
    }

    private void StopEncoder()
    {
        var encoder = _encoder;
        _encoder = null;
        _encoderWidth = 0;
        _encoderHeight = 0;
        if (encoder is null) return;
        try
        {
            if (!encoder.HasExited)
            {
                encoder.StandardInput.Close();
                if (!encoder.WaitForExit(500))
                    encoder.Kill(true);
            }
        }
        finally
        {
            encoder.Dispose();
        }
    }

    public async ValueTask DisposeAsync()
    {
        _cts?.Cancel();
        StopEncoder();
        try
        {
            if (_receiveTask is not null) await _receiveTask;
            if (_pruneTask is not null) await _pruneTask;
        }
        catch (OperationCanceledException) { }
        _udp?.Dispose();
        _cts?.Dispose();
    }

    private static int FindNextStartCode(byte[] bytes, int offset)
    {
        for (var i = offset; i <= bytes.Length - 3; i++)
        {
            if (bytes[i] == 0 && bytes[i + 1] == 0 &&
                (bytes[i + 2] == 1 || (i + 3 < bytes.Length && bytes[i + 2] == 0 && bytes[i + 3] == 1)))
                return i;
        }
        return -1;
    }

    private static int StartCodeLength(byte[] bytes, int offset)
    {
        if (offset + 3 < bytes.Length && bytes[offset] == 0 && bytes[offset + 1] == 0 &&
            bytes[offset + 2] == 0 && bytes[offset + 3] == 1)
            return 4;
        return 3;
    }

    private sealed class ClientSession
    {
        public ClientSession(byte[] token)
        {
            Token = token;
        }

        public byte[] Token { get; }
        public IPEndPoint? ClientEndpoint { get; set; }
        public long LastSeen { get; set; }
        public bool Joined { get; set; }
    }
}
