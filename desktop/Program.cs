using System.Diagnostics;
using System.Reflection;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Win32;

namespace Pager;

static class Program
{
    [STAThread]
    static void Main()
    {
        using var mutex = new Mutex(true, "PAGER.SingleInstance", out var first);
        if (!first) { MessageBox.Show("O PAGER já está aberto, perto do relógio.", "PAGER"); return; }
        ApplicationConfiguration.Initialize();
        Application.Run(new MainForm());
    }
}

sealed class MainForm : Form
{
    readonly WebView2 web = new() { Dock = DockStyle.Fill };
    readonly NotifyIcon tray = new() { Text = "PAGER", Visible = true };
    readonly Uri site = new(typeof(MainForm).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
        .First(a => a.Key == "PagerUrl").Value!);
    CoreWebView2Notification? lastNotification;
    bool quitting;

    public MainForm()
    {
        Text = "PAGER";
        Size = new Size(1200, 800);
        MinimumSize = new Size(420, 560);
        StartPosition = FormStartPosition.CenterScreen;
        Icon = Icon.ExtractAssociatedIcon(Environment.ProcessPath!) ?? SystemIcons.Application;
        Controls.Add(web);
        tray.Icon = Icon;
        var menu = new ContextMenuStrip();
        menu.Items.Add("Abrir", null, (_, _) => Restore());
        menu.Items.Add("Sair", null, (_, _) => { quitting = true; Close(); });
        var startup = new ToolStripMenuItem("Iniciar com o Windows") { Checked = StartsWithWindows, CheckOnClick = true };
        startup.CheckedChanged += (_, _) => StartsWithWindows = startup.Checked;
        menu.Items.Insert(1, startup);
        tray.ContextMenuStrip = menu;
        Shown += (_, _) =>
        {
            if (Environment.GetCommandLineArgs().Contains("--background")) Hide();
            else if (StartsWithWindows) StartsWithWindows = true; // atualiza o caminho depois de trocar o exe
            else AskStartup(startup);
        };
        tray.DoubleClick += (_, _) => Restore();
        tray.BalloonTipClicked += (_, _) => { Restore(); lastNotification?.ReportClicked(); };
        Load += async (_, _) => await StartAsync();
    }

    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

    static bool StartsWithWindows
    {
        get
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKey);
            return key?.GetValue("PAGER") is not null;
        }
        set
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            if (value) key.SetValue("PAGER", $"\"{Environment.ProcessPath}\" --background");
            else key.DeleteValue("PAGER", false);
        }
    }

    static void AskStartup(ToolStripMenuItem startup)
    {
        var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PAGER");
        var asked = Path.Combine(folder, "startup-asked");
        if (File.Exists(asked)) return;
        Directory.CreateDirectory(folder);
        File.WriteAllText(asked, "");
        if (MessageBox.Show("Deixar o PAGER sempre em segundo plano, iniciando junto com o Windows?", "PAGER",
                MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes)
            startup.Checked = true;
    }

    void Restore()
    {
        Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
    }

    // Fechar só esconde, para as notificações continuarem chegando.
    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!quitting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
        }
        else tray.Visible = false;
        base.OnFormClosing(e);
    }

    static void OpenOutside(string address)
    {
        if (Uri.TryCreate(address, UriKind.Absolute, out var uri) &&
            (uri.Scheme == Uri.UriSchemeHttps || uri.Scheme == Uri.UriSchemeHttp))
            Process.Start(new ProcessStartInfo(uri.AbsoluteUri) { UseShellExecute = true });
    }

    bool IsSite(string address) => Uri.TryCreate(address, UriKind.Absolute, out var uri) &&
        uri.Scheme == site.Scheme && uri.Host == site.Host;

    async Task StartAsync()
    {
        try
        {
            var data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PAGER");
            await web.EnsureCoreWebView2Async(await CoreWebView2Environment.CreateAsync(null, data));
            var core = web.CoreWebView2;
            core.PermissionRequested += (_, e) =>
            {
                if (IsSite(e.Uri) && e.PermissionKind is CoreWebView2PermissionKind.Microphone
                    or CoreWebView2PermissionKind.Camera or CoreWebView2PermissionKind.Notifications)
                    e.State = CoreWebView2PermissionState.Allow;
            };
            core.NotificationReceived += (_, e) =>
            {
                e.Handled = true;
                lastNotification = e.Notification;
                lastNotification.ReportShown();
                var body = lastNotification.Body;
                tray.ShowBalloonTip(5000, lastNotification.Title,
                    string.IsNullOrEmpty(body) ? "Nova notificação" : body, ToolTipIcon.None);
            };
            core.NavigationStarting += (_, e) =>
            {
                if (!IsSite(e.Uri)) { e.Cancel = true; OpenOutside(e.Uri); }
            };
            core.NewWindowRequested += (_, e) => { e.Handled = true; OpenOutside(e.Uri); };
            await core.AddScriptToExecuteOnDocumentCreatedAsync(
                "if (navigator.serviceWorker) navigator.serviceWorker.getRegistration = async () => undefined;");
            var build = typeof(MainForm).Assembly.GetName().Version!.Build;
            await core.AddScriptToExecuteOnDocumentCreatedAsync($"window.PAGER_APP_VERSION = {build};");
            core.Navigate(site.AbsoluteUri);
        }
        catch (Exception error)
        {
            MessageBox.Show("Não foi possível abrir o PAGER: " + error.Message, "PAGER");
            quitting = true;
            Close();
        }
    }
}
