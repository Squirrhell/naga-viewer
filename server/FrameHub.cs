namespace ViewerMvp.Server;

public sealed class StreamOptions
{
    public int Port { get; set; } = 5000;
    public int Fps { get; set; } = 30;
    public int Quality { get; set; } = 85;   // Qualité H.264 (1-100)
    public int MaxWidth { get; set; } = 1280; // 0 = pas de redimensionnement
    public string Pin { get; set; } = "";    // vide = généré au démarrage
    public string OutputDeviceName { get; set; } = "";
}

public sealed class FrameHub
{
    private int _viewers;

    public int Viewers => Volatile.Read(ref _viewers);

    public void AddViewer() => Interlocked.Increment(ref _viewers);

    public void RemoveViewer() => Interlocked.Decrement(ref _viewers);
}
