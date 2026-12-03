namespace ViewerMvp.Server;

public sealed class DisplaySelection(string deviceName)
{
    private string _deviceName = deviceName;

    public string DeviceName
    {
        get => Volatile.Read(ref _deviceName);
        set => Volatile.Write(ref _deviceName, value);
    }
}
