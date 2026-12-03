namespace ViewerMvp.Server;

public sealed class StreamOptions
{
    public int Port { get; set; } = 5000;
    public int Fps { get; set; } = 30;
    public int Quality { get; set; } = 70;   // JPEG 1-100
    public int MaxWidth { get; set; } = 1280; // 0 = pas de redimensionnement
    public string Pin { get; set; } = "";    // vide = généré au démarrage
    public string OutputDeviceName { get; set; } = "";
}

/// <summary>
/// Point central : la capture publie des frames JPEG, chaque viewer HTTP attend la suivante.
/// </summary>
public sealed class FrameHub
{
    private readonly object _lock = new();
    private TaskCompletionSource _tcs = NewTcs();
    private int _viewers;

    public byte[]? Latest { get; private set; }
    public long Seq { get; private set; }
    public int Viewers => Volatile.Read(ref _viewers);

    private static TaskCompletionSource NewTcs() =>
        new(TaskCreationOptions.RunContinuationsAsynchronously);

    public void AddViewer() => Interlocked.Increment(ref _viewers);

    public void RemoveViewer()
    {
        if (Interlocked.Decrement(ref _viewers) == 0)
        {
            // Plus personne : on oublie la dernière image pour ne jamais servir une image périmée.
            lock (_lock) { Latest = null; }
        }
    }

    public void Publish(byte[] jpeg)
    {
        TaskCompletionSource old;
        lock (_lock)
        {
            Latest = jpeg;
            Seq++;
            old = _tcs;
            _tcs = NewTcs();
        }
        old.TrySetResult();
    }

    public void Clear()
    {
        lock (_lock) { Latest = null; }
    }

    public async Task<(byte[] Frame, long Seq)> WaitNextAsync(long lastSeq, CancellationToken ct)
    {
        while (true)
        {
            Task wait;
            lock (_lock)
            {
                if (Latest != null && Seq != lastSeq) return (Latest, Seq);
                wait = _tcs.Task;
            }
            await wait.WaitAsync(ct);
        }
    }
}
