using Microsoft.Win32;
using System.Windows.Forms;

namespace ViewerMvp.Server;

internal static class WindowsStartup
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string ValueName = "Naga-Viewer";
    private const string StartInTrayArgument = "--background";

    public static bool IsLaunchAtLoginEnabled()
    {
        using var runKey = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: false);
        var command = runKey?.GetValue(ValueName) as string;
        return string.Equals(command, CreateCommand(), StringComparison.OrdinalIgnoreCase);
    }

    public static void SetLaunchAtLoginEnabled(bool enabled)
    {
        if (enabled)
        {
            using var runKey = Registry.CurrentUser.CreateSubKey(RunKeyPath, writable: true)
                ?? throw new IOException("Impossible d'ouvrir la clé de démarrage de Windows.");
            runKey.SetValue(ValueName, CreateCommand(), RegistryValueKind.String);
            return;
        }

        using var existingKey = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true);
        existingKey?.DeleteValue(ValueName, throwOnMissingValue: false);
    }

    private static string CreateCommand() =>
        $"\"{Application.ExecutablePath}\" {StartInTrayArgument}";
}
