// MarqueeVR-Setup.exe: installs Marquee VR for this Windows user (no administrator needed), and,
// copied into the install folder as uninstall.exe, removes it again.
// The app itself travels inside as the resource "app.zip". Built by make-setup.ps1.
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

[assembly: AssemblyTitle("Marquee VR setup")]
[assembly: AssemblyProduct("Marquee VR")]
[assembly: AssemblyVersion("0.1.0.0")]
[assembly: AssemblyFileVersion("0.1.0.0")]

static class Setup {
  public const string Name = "Marquee VR";
  public const string Version = "0.1.0";
  public const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\MarqueeVR";
  public const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

  public static readonly Color Background = Color.FromArgb(0x1A, 0x14, 0x10);
  public static readonly Color Raised = Color.FromArgb(0x2A, 0x22, 0x1C);
  public static readonly Color Gold = Color.FromArgb(0xF2, 0xC1, 0x4E);
  public static readonly Color Muted = Color.FromArgb(0xB8, 0xAA, 0x98);

  [STAThread]
  static int Main(string[] args) {
    Application.EnableVisualStyles();
    Application.SetCompatibleTextRenderingDefault(false);
    string self = Application.ExecutablePath;
    // Uninstalling: run from a copy in Temp, so the install folder (with this file in it) can go.
    if (args.Length >= 2 && args[0] == "/uninstall-from") {
      return Uninstaller.Run(args[1]) ? 0 : 1;
    }
    if (Path.GetFileName(self).ToLowerInvariant().StartsWith("uninstall") || Array.IndexOf(args, "/uninstall") >= 0) {
      string copy = Path.Combine(Path.GetTempPath(), "MarqueeVR-uninstall.exe");
      File.Copy(self, copy, true);
      Process.Start(copy, "/uninstall-from \"" + Path.GetDirectoryName(self) + "\"");
      return 0;
    }
    Application.Run(new SetupForm());
    return 0;
  }

  /** Stops Marquee VR if it's running from [folder], so its files can be replaced or removed. */
  public static void StopRunning(string folder) {
    string prefix = Path.GetFullPath(folder).TrimEnd('\\') + "\\";
    foreach (Process process in Process.GetProcesses()) {
      try {
        string path = process.MainModule.FileName;
        if (path.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) {
          process.Kill();
          process.WaitForExit(5000);
        }
      } catch (Exception) {
        // Other people's and system processes can't be looked at; they aren't ours anyway.
      }
    }
  }

  public static string StartMenuShortcut() {
    return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), Name + ".lnk");
  }

  public static string DesktopShortcut() {
    return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), Name + ".lnk");
  }

  /** A Windows shortcut, made with the shell's own scripting object. */
  public static void MakeShortcut(string file, string target, string arguments, string description) {
    Type type = Type.GetTypeFromProgID("WScript.Shell");
    object shell = Activator.CreateInstance(type);
    object link = type.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, shell, new object[] { file });
    Type linkType = link.GetType();
    linkType.InvokeMember("TargetPath", BindingFlags.SetProperty, null, link, new object[] { target });
    linkType.InvokeMember("Arguments", BindingFlags.SetProperty, null, link, new object[] { arguments });
    linkType.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, link, new object[] { Path.GetDirectoryName(target) });
    linkType.InvokeMember("IconLocation", BindingFlags.SetProperty, null, link, new object[] { target + ",0" });
    linkType.InvokeMember("Description", BindingFlags.SetProperty, null, link, new object[] { description });
    linkType.InvokeMember("Save", BindingFlags.InvokeMethod, null, link, null);
  }

  public static Label Text(string text, float size, Color color, bool bold) {
    Label label = new Label();
    label.Text = text;
    label.AutoSize = false;
    label.ForeColor = color;
    label.BackColor = Color.Transparent;
    label.Font = new Font("Segoe UI", size, bold ? FontStyle.Bold : FontStyle.Regular);
    return label;
  }

  public static Button GoldButton(string text, bool primary) {
    Button button = new Button();
    button.Text = text;
    button.FlatStyle = FlatStyle.Flat;
    button.FlatAppearance.BorderSize = primary ? 0 : 1;
    button.FlatAppearance.BorderColor = Muted;
    button.BackColor = primary ? Gold : Background;
    button.ForeColor = primary ? Background : Color.White;
    button.Font = new Font("Segoe UI", 10.5f, FontStyle.Bold);
    button.Cursor = Cursors.Hand;
    return button;
  }
}

class SetupForm : Form {
  readonly TextBox folder = new TextBox();
  readonly CheckBox desktop = new CheckBox();
  readonly CheckBox startup = new CheckBox();
  readonly CheckBox open = new CheckBox();
  readonly CheckBox steam = new CheckBox();
  readonly CheckBox vrLibrary = new CheckBox();
  readonly ProgressBar progress = new ProgressBar();
  readonly Label status;
  readonly Button install;
  readonly Button openNow;
  /** Steam closing and opening again, while it does. */
  Thread steamRestart;
  bool steamVr = true;
  string installedIn;
  readonly Button browse;
  bool finished;

  public SetupForm() {
    Text = Setup.Name + " setup";
    Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
    FormBorderStyle = FormBorderStyle.FixedSingle;
    MaximizeBox = false;
    StartPosition = FormStartPosition.CenterScreen;
    BackColor = Setup.Background;
    ForeColor = Color.White;
    Font = new Font("Segoe UI", 10f);
    AutoScaleMode = AutoScaleMode.Dpi;
    int extra = SteamLibrary.Installed ? 60 : 0;
    ClientSize = new Size(560, 400 + extra);

    PictureBox logo = new PictureBox();
    logo.Image = new Icon(Icon, 64, 64).ToBitmap();
    logo.SizeMode = PictureBoxSizeMode.Zoom;
    logo.SetBounds(28, 26, 56, 56);
    Controls.Add(logo);

    Label title = Setup.Text("Marquee VR", 20f, Setup.Gold, true);
    title.SetBounds(96, 22, 420, 40);
    Controls.Add(title);
    Label line = Setup.Text("Your Plex library in a virtual cinema. Version " + Setup.Version + ".", 10f, Setup.Muted, false);
    line.SetBounds(98, 60, 440, 24);
    Controls.Add(line);

    Label where = Setup.Text("Install in", 10f, Color.White, true);
    where.SetBounds(28, 108, 200, 22);
    Controls.Add(where);
    folder.Text = ExistingFolder() ?? Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"Programs\Marquee VR");
    folder.BackColor = Setup.Raised;
    folder.ForeColor = Color.White;
    folder.BorderStyle = BorderStyle.FixedSingle;
    folder.SetBounds(28, 134, 400, 28);
    Controls.Add(folder);
    browse = Setup.GoldButton("Browse…", false);
    browse.SetBounds(438, 132, 94, 30);
    browse.Click += delegate { Browse(); };
    Controls.Add(browse);

    Option(desktop, "Put a shortcut on the desktop", true, 180);
    Option(startup, "Start with Windows, by the clock (passes friends on to your Quest's rooms)", true, 210);
    Option(open, "Open Marquee VR when setup finishes", true, 240);
    if (extra > 0) {
      Option(steam, "Add it to Steam, with its artwork", true, 270);
      Option(vrLibrary, "Also list it in SteamVR's library (Steam then tags it as VR)", true, 300);
      vrLibrary.Left = 52;
      vrLibrary.Width = 480;
      steam.CheckedChanged += delegate { vrLibrary.Enabled = steam.Checked; };
    }

    progress.SetBounds(28, 290 + extra, 504, 10);
    progress.Visible = false;
    Controls.Add(progress);
    status = Setup.Text(SteamLibrary.Installed
        ? "About 300 MB. Besides this folder, only your Start menu and, if you choose, Steam's library are changed."
        : "About 300 MB. Nothing outside this folder and your Start menu is changed.", 9.5f, Setup.Muted, false);
    status.SetBounds(28, 306 + extra, 504, 40);
    Controls.Add(status);

    install = Setup.GoldButton(ExistingFolder() != null ? "Update" : "Install", true);
    install.SetBounds(392, 348 + extra, 140, 38);
    install.Click += delegate { Install(); };
    Controls.Add(install);
    AcceptButton = install;

    openNow = Setup.GoldButton("Open now", false);
    openNow.SetBounds(236, 348 + extra, 140, 38);
    openNow.Visible = false;
    openNow.Click += delegate { OpenNow(); };
    Controls.Add(openNow);
  }

  void Option(CheckBox box, string text, bool on, int top) {
    box.Text = text;
    box.Checked = on;
    box.ForeColor = Color.White;
    box.BackColor = Color.Transparent;
    box.SetBounds(28, top, 504, 26);
    Controls.Add(box);
  }

  static string ExistingFolder() {
    using (RegistryKey key = Registry.CurrentUser.OpenSubKey(Setup.UninstallKey)) {
      if (key == null) return null;
      string location = key.GetValue("InstallLocation") as string;
      return string.IsNullOrEmpty(location) ? null : location;
    }
  }

  void Browse() {
    using (FolderBrowserDialog dialog = new FolderBrowserDialog()) {
      dialog.Description = "Choose where Marquee VR goes. A \"Marquee VR\" folder is made inside it.";
      if (dialog.ShowDialog(this) == DialogResult.OK) folder.Text = Path.Combine(dialog.SelectedPath, "Marquee VR");
    }
  }

  void Install() {
    if (finished) {
      Close();
      return;
    }
    string target = folder.Text.Trim();
    if (target.Length == 0) return;
    bool desktopLink = desktop.Checked, atStartup = startup.Checked, openAfter = open.Checked;
    bool toSteam = steam.Checked && SteamLibrary.Installed;
    bool inVrLibrary = vrLibrary.Checked;
    steamVr = inVrLibrary;
    foreach (Control control in Controls) if (control is CheckBox || control is Button || control is TextBox) control.Enabled = false;
    progress.Visible = true;
    status.Text = "Installing…";
    Thread worker = new Thread(delegate() {
      try {
        Copy(target);
        Finish(target, desktopLink, atStartup);
        string steamProblem = null;
        if (toSteam) {
          try {
            SteamLibrary.Add(Path.Combine(target, "MarqueeVR.exe"), inVrLibrary);
          } catch (Exception e) {
            steamProblem = e.Message;
          }
        }
        BeginInvoke((MethodInvoker) delegate { Done(target, openAfter, toSteam, steamProblem); });
      } catch (Exception e) {
        BeginInvoke((MethodInvoker) delegate { Failed(e); });
      }
    });
    worker.IsBackground = true;
    worker.Start();
  }

  void Copy(string target) {
    Setup.StopRunning(target);
    Directory.CreateDirectory(target);
    // Old jars and runtime files would linger next to new ones, and Java loads every jar it finds.
    foreach (string part in new string[] { "lib", "runtime", "native" }) {
      string path = Path.Combine(target, part);
      if (Directory.Exists(path)) Directory.Delete(path, true);
    }
    string root = Path.GetFullPath(target).TrimEnd('\\') + "\\";
    using (Stream stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("app.zip"))
    using (ZipArchive zip = new ZipArchive(stream, ZipArchiveMode.Read)) {
      int count = zip.Entries.Count, done = 0;
      foreach (ZipArchiveEntry entry in zip.Entries) {
        string path = Path.GetFullPath(Path.Combine(target, entry.FullName));
        if (!path.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue; // Never outside the folder.
        if (entry.FullName.EndsWith("/")) {
          Directory.CreateDirectory(path);
        } else {
          Directory.CreateDirectory(Path.GetDirectoryName(path));
          entry.ExtractToFile(path, true);
        }
        done++;
        if (done % 25 == 0 || done == count) {
          int percent = done * 100 / count;
          BeginInvoke((MethodInvoker) delegate { progress.Value = percent; });
        }
      }
    }
    File.Copy(Application.ExecutablePath, Path.Combine(target, "uninstall.exe"), true);
  }

  static void Finish(string target, bool desktopLink, bool atStartup) {
    string exe = Path.Combine(target, "MarqueeVR.exe");
    Setup.MakeShortcut(Setup.StartMenuShortcut(), exe, "", "Watch your Plex library in a virtual cinema");
    if (desktopLink) Setup.MakeShortcut(Setup.DesktopShortcut(), exe, "", "Watch your Plex library in a virtual cinema");
    else if (File.Exists(Setup.DesktopShortcut())) File.Delete(Setup.DesktopShortcut());
    using (RegistryKey run = Registry.CurrentUser.CreateSubKey(Setup.RunKey)) {
      if (atStartup) run.SetValue(Setup.Name, "\"" + exe + "\" --background");
      else run.DeleteValue(Setup.Name, false);
    }
    long size = 0;
    foreach (string file in Directory.GetFiles(target, "*", SearchOption.AllDirectories)) size += new FileInfo(file).Length;
    using (RegistryKey key = Registry.CurrentUser.CreateSubKey(Setup.UninstallKey)) {
      key.SetValue("DisplayName", Setup.Name);
      key.SetValue("DisplayVersion", Setup.Version);
      key.SetValue("Publisher", Setup.Name);
      key.SetValue("DisplayIcon", exe);
      key.SetValue("InstallLocation", target);
      key.SetValue("UninstallString", "\"" + Path.Combine(target, "uninstall.exe") + "\"");
      key.SetValue("NoModify", 1, RegistryValueKind.DWord);
      key.SetValue("NoRepair", 1, RegistryValueKind.DWord);
      key.SetValue("EstimatedSize", (int) (size / 1024), RegistryValueKind.DWord);
    }
  }

  void Done(string target, bool openAfter, bool toSteam, string steamProblem) {
    progress.Value = 100;
    status.Text = "Marquee VR is installed. It's in your Start menu, and lives by the clock while it runs.";
    install.Text = "Close";
    install.Enabled = true;
    finished = true;
    installedIn = target;
    openNow.Visible = true;
    AcceptButton = openNow;
    if (steamProblem != null) {
      MessageBox.Show(this, "Marquee VR is installed, but it couldn't be added to Steam: " + steamProblem +
          "\n\nYou can add it yourself with Add a Non-Steam Game, with --play as its launch option.",
          "Marquee VR setup", MessageBoxButtons.OK, MessageBoxIcon.Warning);
    } else if (toSteam && SteamLibrary.Running) {
      // Steam reads its library only as it starts.
      if (MessageBox.Show(this, "Marquee VR is in your Steam library now, but Steam is open and won't show it until it restarts." +
              "\n\nRestart Steam now?", "Marquee VR setup", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes) {
        string exe = Path.Combine(target, "MarqueeVR.exe");
        bool vr = steamVr;
        steamRestart = new Thread(delegate() { SteamLibrary.Restart(delegate { SteamLibrary.Add(exe, vr); }); });
        steamRestart.IsBackground = false;
        steamRestart.Start();
      }
    }
    if (openAfter) OpenNow();
  }

  /**
   * Opens Marquee VR and closes setup. While Steam restarts, it waits for Steam to be back and
   * signed in first, so Marquee VR opens through Steam and Steam knows it's running.
   */
  void OpenNow() {
    string target = installedIn;
    if (target == null) return;
    openNow.Enabled = false;
    install.Enabled = false;
    Thread restart = steamRestart;
    if (restart != null && (restart.IsAlive || !SteamLibrary.Ready)) {
      status.Text = "Waiting for Steam to restart, then Marquee VR opens…";
    }
    Thread opener = new Thread(delegate() {
      if (restart != null) {
        restart.Join();
        SteamLibrary.WaitUntilReady(90);
      }
      BeginInvoke((MethodInvoker) delegate {
        ProcessStartInfo start = new ProcessStartInfo(Path.Combine(target, "MarqueeVR.exe"));
        start.WorkingDirectory = target;
        Process.Start(start);
        Close();
      });
    });
    opener.IsBackground = true;
    opener.Start();
  }

  void Failed(Exception e) {
    progress.Visible = false;
    status.ForeColor = Color.FromArgb(0xFF, 0x8A, 0x80);
    status.Text = "Setup couldn't finish: " + e.Message;
    foreach (Control control in Controls) if (control is CheckBox || control is Button || control is TextBox) control.Enabled = true;
  }
}

static class Uninstaller {
  public static bool Run(string folder) {
    if (MessageBox.Show("Remove Marquee VR from this PC?\n\nYour Plex sign-in and settings in AppData are kept, in case you install it again.",
            "Uninstall Marquee VR", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) {
      return false;
    }
    try {
      Setup.StopRunning(folder);
      Thread.Sleep(500);
      if (File.Exists(Path.Combine(folder, "MarqueeVR.exe")) && Directory.Exists(folder)) Directory.Delete(folder, true);
      if (File.Exists(Setup.StartMenuShortcut())) File.Delete(Setup.StartMenuShortcut());
      if (File.Exists(Setup.DesktopShortcut())) File.Delete(Setup.DesktopShortcut());
      using (RegistryKey run = Registry.CurrentUser.CreateSubKey(Setup.RunKey)) run.DeleteValue(Setup.Name, false);
      Registry.CurrentUser.DeleteSubKeyTree(Setup.UninstallKey, false);
      try { SteamLibrary.Remove(folder); } catch (Exception) { } // Steam's own list can be tidied by hand.
      MessageBox.Show("Marquee VR has been removed.", "Uninstall Marquee VR", MessageBoxButtons.OK, MessageBoxIcon.Information);
      return true;
    } catch (Exception e) {
      MessageBox.Show("Marquee VR couldn't be removed completely: " + e.Message + "\n\nQuit it from the tray and try again.",
          "Uninstall Marquee VR", MessageBoxButtons.OK, MessageBoxIcon.Warning);
      return false;
    }
  }
}
