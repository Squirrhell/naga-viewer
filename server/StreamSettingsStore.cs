using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Configuration.EnvironmentVariables;
using Microsoft.Extensions.Configuration.Json;
using Microsoft.Extensions.FileProviders;
using System.Text.Json;

namespace ViewerMvp.Server;

internal static class StreamSettingsStore
{
    private const string SettingsFileName = "settings.json";

    private static string SettingsDirectory =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Naga-Viewer");

    private static string SettingsPath => Path.Combine(SettingsDirectory, SettingsFileName);

    public static void AddToConfiguration(IConfigurationBuilder configuration)
    {
        Directory.CreateDirectory(SettingsDirectory);
        var source = new JsonConfigurationSource
        {
            Path = SettingsFileName,
            FileProvider = new PhysicalFileProvider(SettingsDirectory),
            Optional = true,
            ReloadOnChange = false
        };

        var insertAt = configuration.Sources.Count;
        for (var i = 0; i < configuration.Sources.Count; i++)
        {
            if (configuration.Sources[i] is EnvironmentVariablesConfigurationSource)
            {
                insertAt = i;
                break;
            }
        }

        configuration.Sources.Insert(insertAt, source);
    }

    public static void Save(int fps, int quality, int maxWidth)
    {
        Directory.CreateDirectory(SettingsDirectory);
        var settings = new PersistedSettings
        {
            Stream = new PersistedStreamSettings
            {
                Fps = fps,
                Quality = quality,
                MaxWidth = maxWidth
            }
        };

        File.WriteAllText(SettingsPath, JsonSerializer.Serialize(settings, new JsonSerializerOptions
        {
            WriteIndented = true
        }));
    }

    private sealed class PersistedSettings
    {
        public PersistedStreamSettings Stream { get; set; } = new();
    }

    private sealed class PersistedStreamSettings
    {
        public int Fps { get; set; }
        public int Quality { get; set; }
        public int MaxWidth { get; set; }
    }
}
