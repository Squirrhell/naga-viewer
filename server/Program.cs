using System.Security.Cryptography;
using System.Windows.Forms;
using ViewerMvp.Server;

namespace ViewerMvp.Server;

internal static class Program
{
    [STAThread]
    private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();

        var startInTray = args.Any(argument =>
            string.Equals(argument, "--background", StringComparison.OrdinalIgnoreCase));
        var serverArgs = args.Where(argument =>
            !string.Equals(argument, "--background", StringComparison.OrdinalIgnoreCase)).ToArray();

        var builder = WebApplication.CreateBuilder(new WebApplicationOptions
        {
            Args = serverArgs,
            ContentRootPath = AppContext.BaseDirectory
        });
        StreamSettingsStore.AddToConfiguration(builder.Configuration, serverArgs);
        var options = builder.Configuration.GetSection("Stream").Get<StreamOptions>() ?? new StreamOptions();
        if (string.IsNullOrWhiteSpace(options.Pin))
            options.Pin = RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6");

        Application.Run(new MainForm(serverArgs, options, startInTray));
    }
}
