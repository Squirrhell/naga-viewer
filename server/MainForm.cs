using System.Drawing;
using System.Globalization;
using System.Security;
using System.Windows.Forms;

namespace ViewerMvp.Server;

internal sealed class MainForm : Form
{
    private static readonly string ApplicationVersion =
        typeof(MainForm).Assembly
            .GetCustomAttributes(typeof(System.Reflection.AssemblyInformationalVersionAttribute), false)
            .OfType<System.Reflection.AssemblyInformationalVersionAttribute>()
            .FirstOrDefault()?.InformationalVersion.Split('+')[0] ?? "1.0.0";

    private static readonly Color Purple = Color.FromArgb(119, 25, 197);
    private static readonly Color PurpleDark = Color.FromArgb(91, 13, 157);
    private static readonly Color Canvas = Color.FromArgb(244, 241, 247);
    private static readonly Color Ink = Color.FromArgb(39, 31, 46);
    private static readonly Color Muted = Color.FromArgb(112, 103, 120);

    private readonly StreamOptions _options;
    private readonly SharingServer _server;
    private readonly ComboBox _screens = new();
    private readonly ToggleSwitch _toggleSharing = new();
    private readonly Label _status = new();
    private readonly Label _pinCaption = new();
    private readonly Label _pinDisplay = new();
    private readonly TextBox _viewerUrls = new();
    private readonly RoundedButton _shareNavigation = new();
    private readonly RoundedButton _settingsNavigation = new();
    private readonly Label _pageTitle = new();
    private readonly Panel _sharePage = new();
    private readonly Panel _settingsPage = new();
    private readonly ToggleSwitch _startupSwitch = new();
    private readonly TextBox _fpsInput = new();
    private readonly TextBox _maxWidthInput = new();
    private readonly TextBox _qualityInput = new();
    private readonly RoundedButton _saveSettingsButton = new();
    private readonly Label _settingsStatus = new();
    private readonly NotifyIcon _trayIcon = new();
    private readonly ToolStripMenuItem _trayShareItem = new("Activer le partage");
    private readonly bool _startInTray;
    private bool _exitRequested;
    private bool _allowClose;
    private bool _closing;
    private bool _busy;

    public MainForm(string[] args, StreamOptions options, bool startInTray = false)
    {
        _options = options;
        _server = new SharingServer(args, options);
        _startInTray = startInTray;

        Text = "Naga-Viewer";
        ClientSize = new Size(840, 520);
        MinimumSize = new Size(760, 480);
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        BackColor = Canvas;
        Font = new Font("Segoe UI", 9.5f);
        var applicationIconPath = Path.Combine(AppContext.BaseDirectory, "Resources", "Naga-Viewer.ico");
        var applicationIcon = new System.Drawing.Icon(applicationIconPath, 128, 128);
        Icon = applicationIcon;
        _trayIcon.Icon = applicationIcon;

        var shell = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 2,
            RowCount = 1,
            Margin = Padding.Empty,
            Padding = Padding.Empty,
            BackColor = Canvas
        };
        shell.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 190));
        shell.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        shell.Controls.Add(BuildSidebar(), 0, 0);
        shell.Controls.Add(BuildMainArea(), 1, 0);
        Controls.Add(shell);

        ConfigureSharePage();
        ConfigureSettingsPage();
        LoadScreens();
        _screens.SelectedIndexChanged += ScreenSelectionChanged;
        _toggleSharing.Toggled += ToggleSharing;
        _shareNavigation.Click += (_, _) => ShowPage(settings: false);
        _settingsNavigation.Click += (_, _) => ShowPage(settings: true);
        ConfigureTrayMenu();
    }

    private Control BuildSidebar()
    {
        var layout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 1,
            RowCount = 3,
            Padding = new Padding(12, 14, 12, 12),
            BackColor = Purple
        };
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 74));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 32));

        var brand = new Panel { Dock = DockStyle.Fill, BackColor = Purple };
        var brandIcon = new PictureBox
        {
            Image = Icon?.ToBitmap() ?? SystemIcons.Application.ToBitmap(),
            Location = new Point(2, 9),
            Size = new Size(44, 44),
            SizeMode = PictureBoxSizeMode.Zoom,
            BackColor = Color.Transparent
        };
        var brandTitle = new Label
        {
            AutoSize = true,
            Location = new Point(56, 12),
            Text = "Naga-Viewer",
            ForeColor = Color.White,
            Font = new Font(Font, FontStyle.Bold)
        };
        var brandSubtitle = new Label
        {
            AutoSize = true,
            Location = new Point(57, 34),
            Text = "SERVEUR WINDOWS",
            ForeColor = Color.FromArgb(228, 209, 245),
            Font = new Font("Segoe UI", 7.5f, FontStyle.Bold)
        };
        brand.Controls.AddRange([brandIcon, brandTitle, brandSubtitle]);

        var navigation = new FlowLayoutPanel
        {
            Dock = DockStyle.Fill,
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false,
            BackColor = Purple,
            Padding = new Padding(0, 8, 0, 0)
        };
        ConfigureNavigationButton(_shareNavigation, "Partage", active: true);
        _shareNavigation.IconGlyph = "\uE701";
        ConfigureNavigationButton(_settingsNavigation, "Paramètres", active: false);
        _settingsNavigation.IconGlyph = "\uE713";
        _shareNavigation.Margin = new Padding(0, 0, 0, 8);
        _settingsNavigation.Margin = new Padding(0, 0, 0, 8);
        navigation.Controls.AddRange([_shareNavigation, _settingsNavigation]);
        navigation.Resize += (_, _) =>
        {
            _shareNavigation.Width = navigation.ClientSize.Width;
            _settingsNavigation.Width = navigation.ClientSize.Width;
        };

        var footer = new Label
        {
            Dock = DockStyle.Fill,
            Text = $"Naga-Viewer v{ApplicationVersion}",
            TextAlign = ContentAlignment.MiddleLeft,
            ForeColor = Color.FromArgb(228, 209, 245),
            Font = new Font("Segoe UI", 8.5f)
        };

        layout.Controls.Add(brand, 0, 0);
        layout.Controls.Add(navigation, 0, 1);
        layout.Controls.Add(footer, 0, 2);
        return layout;
    }

    private static void ConfigureNavigationButton(RoundedButton button, string text, bool active)
    {
        button.Text = text;
        button.BackColor = Purple;
        button.ForeColor = Color.White;
        button.FlatAppearance.MouseOverBackColor = Color.FromArgb(145, 66, 207);
        button.FlatAppearance.MouseDownBackColor = PurpleDark;
        button.IsActive = active;
        button.Size = new Size(150, 44);
        button.CornerRadius = 11;
        button.Font = new Font("Segoe UI", 9.5f);
    }

    private Control BuildMainArea()
    {
        var layout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 1,
            RowCount = 2,
            BackColor = Canvas,
            Margin = Padding.Empty,
            Padding = Padding.Empty
        };
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 60));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));

        var header = new Panel { Dock = DockStyle.Fill, BackColor = Color.White };
        _pageTitle.AutoSize = true;
        _pageTitle.Location = new Point(26, 16);
        _pageTitle.Text = "Partage d'écran";
        _pageTitle.ForeColor = Ink;
        _pageTitle.Font = new Font("Segoe UI", 15, FontStyle.Bold);

        header.Controls.Add(_pageTitle);

        var content = new Panel
        {
            Dock = DockStyle.Fill,
            BackColor = Canvas,
            Padding = new Padding(24, 18, 24, 22)
        };
        _sharePage.Dock = DockStyle.Fill;
        _settingsPage.Dock = DockStyle.Fill;
        _settingsPage.Visible = false;
        content.Controls.Add(_sharePage);
        content.Controls.Add(_settingsPage);

        layout.Controls.Add(header, 0, 0);
        layout.Controls.Add(content, 0, 1);
        return layout;
    }

    private void ConfigureSharePage()
    {
        _sharePage.BackColor = Canvas;

        var pageLayout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 1,
            RowCount = 2,
            BackColor = Canvas,
            Margin = Padding.Empty,
            Padding = Padding.Empty
        };
        pageLayout.RowStyles.Add(new RowStyle(SizeType.Absolute, 210));
        pageLayout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));

        var screenCard = new RoundedPanel
        {
            Dock = DockStyle.Fill,
            BackColor = Color.White,
            CornerRadius = 16,
            Padding = new Padding(20)
        };
        var shareTitle = CreateLabel("Activer le partage d'écran", 16, FontStyle.Bold, Ink);
        shareTitle.Location = new Point(20, 16);

        _toggleSharing.Location = new Point(screenCard.Width - 76, 24);
        _toggleSharing.Anchor = AnchorStyles.Top | AnchorStyles.Right;

        var separator = new Panel
        {
            BackColor = Color.FromArgb(236, 232, 240),
            Height = 1,
            Location = new Point(20, 78),
            Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right
        };
        separator.Resize += (_, _) => separator.Width = Math.Max(0, screenCard.ClientSize.Width - 40);

        var screenLabel = CreateLabel("Écran à partager", 9, FontStyle.Bold, Ink);
        screenLabel.Location = new Point(20, 94);

        _screens.DropDownStyle = ComboBoxStyle.DropDownList;
        _screens.FlatStyle = FlatStyle.Standard;
        _screens.BackColor = Color.White;
        _screens.ForeColor = Ink;
        _screens.Font = new Font("Segoe UI", 10);
        _screens.Cursor = Cursors.Hand;
        _screens.DropDownHeight = 220;
        _screens.IntegralHeight = true;
        _screens.AccessibleName = "Écran à partager";
        _screens.AccessibleDescription = "Ouvrir la liste déroulante des écrans disponibles.";
        _screens.Location = new Point(20, 117);
        _screens.Size = new Size(360, 30);
        _screens.Anchor = AnchorStyles.Top | AnchorStyles.Left;

        screenCard.Controls.AddRange([
            shareTitle, _toggleSharing, separator, screenLabel, _screens
        ]);
        screenCard.SizeChanged += (_, _) =>
        {
            var width = Math.Max(1, screenCard.ClientSize.Width - _screens.Left - 20);
            _screens.Width = width;
            _screens.DropDownWidth = width;
        };

        var connectionCard = new RoundedPanel
        {
            Dock = DockStyle.Fill,
            BackColor = Color.White,
            CornerRadius = 16,
            Padding = new Padding(20)
        };
        var connectionTitle = CreateLabel("Connexion", 11, FontStyle.Bold, Ink);
        connectionTitle.Location = new Point(20, 14);
        _status.AutoSize = false;
        _status.Location = new Point(20, 40);
        _status.Size = new Size(480, 22);
        _status.Anchor = AnchorStyles.Top | AnchorStyles.Left;
        _status.Text = "Partage désactivé";
        _status.ForeColor = Muted;
        _status.Font = new Font("Segoe UI", 9);

        _pinCaption.AutoSize = true;
        _pinCaption.Location = new Point(20, 66);
        _pinCaption.Text = "Code PIN";
        _pinCaption.ForeColor = Muted;
        _pinCaption.Font = new Font("Segoe UI", 8.5f, FontStyle.Bold);
        _pinCaption.Visible = false;

        _pinDisplay.AutoSize = true;
        _pinDisplay.Location = new Point(20, 82);
        _pinDisplay.ForeColor = Purple;
        _pinDisplay.Font = new Font("Segoe UI", 18, FontStyle.Bold);
        _pinDisplay.Visible = false;

        _viewerUrls.Multiline = true;
        _viewerUrls.ReadOnly = true;
        _viewerUrls.BorderStyle = BorderStyle.None;
        _viewerUrls.BackColor = Color.FromArgb(250, 249, 252);
        _viewerUrls.ForeColor = Ink;
        _viewerUrls.Font = new Font("Segoe UI", 8.5f);
        _viewerUrls.ScrollBars = ScrollBars.Vertical;
        _viewerUrls.Location = new Point(20, 122);
        _viewerUrls.Size = new Size(480, 64);
        _viewerUrls.Anchor = AnchorStyles.Top | AnchorStyles.Left;
        _viewerUrls.AccessibleName = "Adresses HTTPS et empreinte SHA-256 du certificat";
        _viewerUrls.AccessibleDescription =
            "Comparez l'empreinte affichée ici avec celle présentée par l'application Android.";
        _viewerUrls.Visible = false;
        connectionCard.Controls.AddRange([
            connectionTitle, _status, _pinCaption, _pinDisplay, _viewerUrls
        ]);
        connectionCard.SizeChanged += (_, _) =>
        {
            var width = Math.Max(1, connectionCard.ClientSize.Width - _status.Left - 20);
            _status.Width = width;
            _viewerUrls.Width = width;
        };

        pageLayout.Controls.Add(screenCard, 0, 0);
        pageLayout.Controls.Add(connectionCard, 0, 1);
        _sharePage.Controls.Add(pageLayout);
    }

    private void ConfigureSettingsPage()
    {
        _settingsPage.BackColor = Canvas;

        var pageLayout = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 1,
            RowCount = 1,
            BackColor = Canvas,
            Margin = Padding.Empty,
            Padding = Padding.Empty
        };
        pageLayout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));

        var settingsCard = new RoundedPanel
        {
            Dock = DockStyle.Top,
            Height = 304,
            BackColor = Color.White,
            CornerRadius = 16,
            Padding = new Padding(20)
        };

        AddSettingRow(settingsCard, "Port du serveur", _options.Port.ToString(), 20);
        AddSettingInput(settingsCard, "FPS cible (1–120)", _fpsInput, _options.Fps, 1, 120, 55);
        AddSettingInput(settingsCard, "Largeur max. (0 = native)", _maxWidthInput,
            _options.MaxWidth, 0, 7680, 93);
        AddSettingInput(settingsCard, "Qualité vidéo H.264 (1–100)", _qualityInput,
            _options.Quality, 1, 100, 131);

        var startupLabel = CreateLabel("Démarrer avec Windows", 9, FontStyle.Bold, Ink);
        startupLabel.Location = new Point(20, 174);
        _startupSwitch.Location = new Point(settingsCard.Width - 76, 168);
        _startupSwitch.Anchor = AnchorStyles.Top | AnchorStyles.Right;
        _startupSwitch.AccessibleName = "Lancer Naga-Viewer au démarrage de Windows";
        try
        {
            _startupSwitch.SetChecked(WindowsStartup.IsLaunchAtLoginEnabled());
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or SecurityException)
        {
            MessageBox.Show(this,
                $"Impossible de lire le paramètre de démarrage automatique de Windows.\n\n{ex.Message}",
                "Paramètre de démarrage",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error);
        }
        _startupSwitch.Toggled += StartupSettingChanged;
        _saveSettingsButton.Text = "Enregistrer";
        _saveSettingsButton.Location = new Point(20, 216);
        _saveSettingsButton.Size = new Size(132, 36);
        _saveSettingsButton.BackColor = Purple;
        _saveSettingsButton.ForeColor = Color.White;
        _saveSettingsButton.FlatAppearance.MouseOverBackColor = Color.FromArgb(145, 66, 207);
        _saveSettingsButton.FlatAppearance.MouseDownBackColor = PurpleDark;
        _saveSettingsButton.Click += SaveStreamSettings;

        _settingsStatus.AutoSize = false;
        _settingsStatus.Location = new Point(166, 220);
        _settingsStatus.Size = new Size(340, 28);
        _settingsStatus.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right;
        _settingsStatus.ForeColor = Muted;

        settingsCard.Controls.AddRange([
            startupLabel, _startupSwitch, _saveSettingsButton, _settingsStatus
        ]);

        pageLayout.Controls.Add(settingsCard, 0, 0);
        _settingsPage.Controls.Add(pageLayout);
    }

    private static void AddSettingInput(
        Control parent,
        string labelText,
        TextBox input,
        int value,
        int minimum,
        int maximum,
        int top)
    {
        var label = CreateLabel(labelText, 9, FontStyle.Regular, Muted);
        label.Location = new Point(20, top);
        label.Anchor = AnchorStyles.Top | AnchorStyles.Left;

        input.Text = Math.Clamp(value, minimum, maximum).ToString(CultureInfo.InvariantCulture);
        input.Location = new Point(parent.Width - 170, top - 2);
        input.Width = 130;
        input.Anchor = AnchorStyles.Top | AnchorStyles.Right;
        input.BorderStyle = BorderStyle.FixedSingle;
        input.BackColor = Color.White;
        input.ForeColor = Ink;
        input.Font = new Font("Segoe UI", 9.5f);
        input.TextAlign = HorizontalAlignment.Right;
        input.MaxLength = 5;
        input.AccessibleName = labelText;

        parent.Controls.AddRange([label, input]);
    }

    private void SaveStreamSettings(object? sender, EventArgs e)
    {
        if (!TryReadSetting(_fpsInput, "FPS cible", 1, 120, out var fps) ||
            !TryReadSetting(_maxWidthInput, "Largeur maximale", 0, 7680, out var maxWidth) ||
            !TryReadSetting(_qualityInput, "Qualité vidéo", 1, 100, out var quality))
            return;

        try
        {
            StreamSettingsStore.Save(fps, quality, maxWidth);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or SecurityException)
        {
            MessageBox.Show(this,
                $"Impossible d'enregistrer les paramètres du flux.\n\n{ex.Message}",
                "Paramètres du flux",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error);
            return;
        }

        var restartEncoder = _options.Fps != fps || _options.Quality != quality;
        _options.Fps = fps;
        _options.MaxWidth = maxWidth;
        _options.Quality = quality;
        if (restartEncoder)
            _server.RestartEncoder();
        _settingsStatus.Text = "Enregistré et appliqué.";
    }

    private bool TryReadSetting(TextBox input, string settingName, int minimum, int maximum, out int value)
    {
        if (int.TryParse(input.Text, NumberStyles.None, CultureInfo.InvariantCulture, out value) &&
            value >= minimum && value <= maximum)
            return true;

        MessageBox.Show(this,
            $"{settingName} doit être un nombre entier compris entre {minimum} et {maximum}.",
            "Valeur invalide",
            MessageBoxButtons.OK,
            MessageBoxIcon.Warning);
        input.Focus();
        input.SelectAll();
        return false;
    }

    private void ConfigureTrayMenu()
    {
        var menu = new ContextMenuStrip();
        var openItem = new ToolStripMenuItem("Ouvrir Naga-Viewer");
        var quitItem = new ToolStripMenuItem("Quitter");

        openItem.Click += (_, _) => ShowWindow();
        _trayShareItem.Click += ToggleSharingFromTray;
        quitItem.Click += (_, _) => RequestExit();
        menu.Opening += (_, _) => UpdateTrayState();
        menu.Items.Add(openItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(_trayShareItem);
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add(quitItem);

        _trayIcon.Text = "Naga-Viewer — Partage désactivé";
        _trayIcon.ContextMenuStrip = menu;
        _trayIcon.MouseDoubleClick += (_, e) =>
        {
            if (e.Button == MouseButtons.Left) ShowWindow();
        };
        _trayIcon.Visible = true;
        UpdateTrayState();
    }

    private void ShowWindow()
    {
        if (_exitRequested) return;

        ShowInTaskbar = true;
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        if (!Visible) Show();
        Activate();
    }

    private void HideToTray()
    {
        ShowInTaskbar = false;
        Hide();
    }

    private void UpdateTrayState()
    {
        var isRunning = _server.IsRunning;
        _trayShareItem.Text = isRunning ? "Désactiver le partage" : "Activer le partage";
        _trayShareItem.Enabled = !_busy;
        _trayIcon.Text = isRunning
            ? "Naga-Viewer — Partage actif"
            : "Naga-Viewer — Partage désactivé";
    }

    private void ToggleSharingFromTray(object? sender, EventArgs e)
    {
        if (_busy) return;
        _toggleSharing.SetChecked(!_server.IsRunning);
        ToggleSharing(sender, e);
    }

    private void StartupSettingChanged(object? sender, EventArgs e)
    {
        var enabled = _startupSwitch.Checked;
        try
        {
            WindowsStartup.SetLaunchAtLoginEnabled(enabled);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or SecurityException)
        {
            _startupSwitch.SetChecked(!enabled);
            MessageBox.Show(this,
                $"Impossible de modifier le démarrage automatique de Windows.\n\n{ex.Message}",
                "Paramètre de démarrage",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error);
        }
    }

    private static void AddSettingRow(Control parent, string labelText, string valueText, int top)
    {
        var label = CreateLabel(labelText, 9, FontStyle.Regular, Muted);
        label.Location = new Point(20, top);
        var value = CreateLabel(valueText, 9.5f, FontStyle.Bold, Ink);
        value.Location = new Point(190, top);
        value.Anchor = AnchorStyles.Top | AnchorStyles.Left | AnchorStyles.Right;
        parent.Controls.AddRange([label, value]);
    }

    private static Label CreateLabel(string text, float size, FontStyle style, Color color) =>
        new()
        {
            AutoSize = true,
            Text = text,
            ForeColor = color,
            Font = new Font("Segoe UI", size, style)
        };

    private void ShowPage(bool settings)
    {
        _sharePage.Visible = !settings;
        _settingsPage.Visible = settings;
        if (settings) _settingsPage.BringToFront();
        else _sharePage.BringToFront();

        _shareNavigation.IsActive = !settings;
        _settingsNavigation.IsActive = settings;
        _shareNavigation.Invalidate();
        _settingsNavigation.Invalidate();
        _pageTitle.Text = settings ? "Paramètres" : "Partage d'écran";
    }

    private void LoadScreens()
    {
        var screens = Screen.AllScreens;
        foreach (var screen in screens)
        {
            var primary = screen.Primary ? " (principal)" : "";
            _screens.Items.Add(new ScreenChoice(
                screen.DeviceName,
                $"{screen.DeviceName}{primary} — {screen.Bounds.Width} × {screen.Bounds.Height}"));
        }

        var selected = Array.FindIndex(screens, screen => screen.Primary);
        if (!string.IsNullOrWhiteSpace(_options.OutputDeviceName))
        {
            var configured = Array.FindIndex(screens,
                screen => string.Equals(screen.DeviceName, _options.OutputDeviceName, StringComparison.OrdinalIgnoreCase));
            if (configured >= 0) selected = configured;
        }
        if (_screens.Items.Count > 0) _screens.SelectedIndex = Math.Max(0, selected);

        var visibleItems = Math.Clamp(_screens.Items.Count, 1, 3);
        _screens.MaxDropDownItems = visibleItems;
        _screens.DropDownHeight = visibleItems * _screens.ItemHeight + 2;
    }

    private async void ToggleSharing(object? sender, EventArgs e)
    {
        if (_busy || _screens.SelectedItem is not ScreenChoice selected)
        {
            _toggleSharing.SetChecked(_server.IsRunning);
            return;
        }

        _busy = true;
        _toggleSharing.Enabled = false;
        UpdateTrayState();
        try
        {
            if (_server.IsRunning)
            {
                _status.Text = "Arrêt du partage…";
                await _server.StopAsync();
                _status.Text = "Partage désactivé";
                UpdatePinDisplay(isRunning: false);
                _viewerUrls.Visible = false;
            }
            else
            {
                _options.OutputDeviceName = selected.DeviceName;
                _server.SelectDisplay(selected.DeviceName);
                _status.Text = "Démarrage du serveur…";
                await _server.StartAsync();
                _status.Text = "Partage actif";
                UpdatePinDisplay(isRunning: true);
                var urls = SharingServer.GetStreamUrls(_options);
                var viewerAddresses = urls.Count > 0
                    ? string.Join(Environment.NewLine, urls)
                    : "Aucune adresse IPv4 de réseau local disponible.";
                var fingerprint = _server.CertificateFingerprint ?? "Indisponible";
                _viewerUrls.Text =
                    $"{viewerAddresses}{Environment.NewLine}Empreinte TLS SHA-256 : {fingerprint}";
                _viewerUrls.Visible = true;
                if (!string.IsNullOrWhiteSpace(_server.DiscoveryError))
                {
                    MessageBox.Show(this,
                        $"Le partage fonctionne, mais la découverte automatique mDNS est indisponible. " +
                        $"Vous pouvez vous connecter avec l'adresse IP affichée.\n\n{_server.DiscoveryError}",
                        "Découverte automatique indisponible",
                        MessageBoxButtons.OK,
                        MessageBoxIcon.Warning);
                }
            }
        }
        catch (Exception ex)
        {
            var isRunning = _server.IsRunning;
            _status.Text = isRunning ? "Partage actif" : "Partage désactivé";
            UpdatePinDisplay(isRunning);
            _viewerUrls.Visible = isRunning;
            MessageBox.Show(this, ex.Message, "Erreur de partage", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        finally
        {
            _busy = false;
            _toggleSharing.Enabled = true;
            _toggleSharing.SetChecked(_server.IsRunning);
            UpdateTrayState();
            if (_closing) await CloseAfterServerStopsAsync();
        }
    }

    private void ScreenSelectionChanged(object? sender, EventArgs e)
    {
        if (_screens.SelectedItem is not ScreenChoice selected) return;

        _options.OutputDeviceName = selected.DeviceName;
        _server.SelectDisplay(selected.DeviceName);
        if (!_server.IsRunning) return;

        _status.Text = $"Partage actif — écran : {selected.DeviceName}";
    }

    private void UpdatePinDisplay(bool isRunning)
    {
        _pinCaption.Visible = isRunning;
        _pinDisplay.Visible = isRunning;
        if (isRunning) _pinDisplay.Text = _options.Pin;
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!_allowClose)
        {
            e.Cancel = true;
            if (!_exitRequested && e.CloseReason == CloseReason.UserClosing)
            {
                HideToTray();
                return;
            }

            RequestExit();
            return;
        }

        base.OnFormClosing(e);
    }

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        if (_startInTray) HideToTray();
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        if (WindowState == FormWindowState.Minimized && !_exitRequested) HideToTray();
    }

    private void RequestExit()
    {
        if (_closing) return;

        _exitRequested = true;
        _closing = true;
        if (!_busy) _ = CloseAfterServerStopsAsync();
    }

    private async Task CloseAfterServerStopsAsync()
    {
        try
        {
            await _server.DisposeAsync();
        }
        catch (Exception ex)
        {
            MessageBox.Show(this, ex.Message, "Erreur à l'arrêt du partage",
                MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        finally
        {
            _trayIcon.Visible = false;
            _trayIcon.ContextMenuStrip?.Dispose();
            _trayIcon.Dispose();
            _allowClose = true;
            Close();
        }
    }

    private sealed record ScreenChoice(string DeviceName, string Description)
    {
        public override string ToString() => Description;
    }
}
