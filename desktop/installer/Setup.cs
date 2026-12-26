// StormLight-Setup.exe: installs StormLight for this Windows user (no administrator needed), and,
// copied into the install folder as uninstall.exe, removes it again.
// The app itself travels inside as the resource "app.zip". Built by make-setup.ps1.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

[assembly: AssemblyTitle(AppVersion.Name + " setup")]
[assembly: AssemblyProduct(AppVersion.Name)]

static class Setup {
  public const string Name = AppVersion.Name;
  /** The program setup installs. */
  public const string Exe = AppVersion.Name + ".exe";
  public const string Version = AppVersion.Text; // Written by make-setup.ps1.
  public const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\" + AppVersion.Name;
  public const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
  /**
   * The list, kept in the install folder, of what setup put there: one top-level name a line.
   * It's written before anything else and removed after everything else, so a folder with it
   * in is StormLight's even when an install or an uninstall stopped half way.
   */
  public const string Manifest = AppVersion.Test ? "install-files-test.txt" : "install-files.txt"; // So neither takes the other's folder for its own.

  /** A picture built into this program by make-setup.ps1, or null if it was built without it. */
  public static T Art<T>(string name, Func<Stream, T> read) where T : class {
    try {
      Stream stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(name);
      return stream == null ? null : read(stream);
    } catch (Exception) {
      return null;
    }
  }
  /** What every version so far has put in the folder, for installs from before the list was kept. */
  static readonly string[] KnownFiles = { "lib", "runtime", "native", "jcef", Exe, Previous.Exe, "uninstall.exe" };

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
      string copy = Path.Combine(Path.GetTempPath(), AppVersion.Name + "-uninstall.exe");
      try {
        File.Copy(self, copy, true);
        Process.Start(copy, "/uninstall-from \"" + Path.GetDirectoryName(self) + "\"");
      } catch (Exception e) {
        // Most often an uninstall that is already open, holding the copy.
        MessageBox.Show("The uninstaller couldn't start: " + e.Message + "\n\nIf it's already open, finish there. Otherwise try again.",
            "Uninstall " + AppVersion.Name, MessageBoxButtons.OK, MessageBoxIcon.Warning);
        return 1;
      }
      return 0;
    }
    // From the app itself: update the copy in that folder, once the window with that process id has closed.
    if (args.Length >= 2 && args[0] == "/update") {
      int app;
      UpdateForm form = new UpdateForm(args[1], args.Length > 2 && int.TryParse(args[2], out app) ? app : 0);
      Application.Run(form);
      return form.Worked ? 0 : 1;
    }
    if (StartedAgainOutside(self)) return 0;
    Application.Run(new SetupForm());
    return 0;
  }

  /**
   * Started by an app with a private copy of AppData, setup starts itself again from the desktop,
   * so that it, StormLight and Steam after it all use the real one. True if it did.
   */
  static bool StartedAgainOutside(string self) {
    if (!PrivateAppData.Here) return false;
    // Only once: if the new one finds itself in the same place, it carries on there.
    string mark = Path.Combine(Path.GetTempPath(), AppVersion.Name + "-setup-again");
    try {
      if (File.Exists(mark) && DateTime.UtcNow - File.GetLastWriteTimeUtc(mark) < TimeSpan.FromSeconds(20)) {
        File.Delete(mark);
        return false;
      }
      File.WriteAllText(mark, "");
      PrivateAppData.StartOutside(self);
      return true;
    } catch (Exception) {
      return false;
    }
  }

  /** Stops StormLight if it's running from [folder], so its files can be replaced or removed. */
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

  /** StormLight is, or was being, installed in [folder]: only then are files in it ours to replace or remove. */
  public static bool IsInstall(string folder) {
    return File.Exists(Path.Combine(folder, Exe)) || File.Exists(Path.Combine(folder, Previous.Exe)) || File.Exists(Path.Combine(folder, Manifest));
  }

  /** [folder] is somebody else's: it has things in it and StormLight isn't one of them. */
  public static bool HoldsOtherThings(string folder) {
    try {
      if (File.Exists(folder)) return true;
      return Directory.Exists(folder) && !IsInstall(folder) && Directory.GetFileSystemEntries(folder).Length > 0;
    } catch (Exception) {
      return true; // It can't be looked into, so it isn't ours.
    }
  }

  /** A plain name directly inside the install folder, never a path that could lead out of it. */
  static bool PlainName(string name) {
    return name.Length > 0 && name != "." && name != ".." && name.IndexOfAny(new char[] { '\\', '/', ':' }) < 0
        && name.IndexOfAny(Path.GetInvalidFileNameChars()) < 0;
  }

  /** The top-level name of a path inside the app's zip, or null where it has none worth keeping. */
  public static string TopName(string entry) {
    string name = entry.Split('/', '\\')[0].Trim();
    return PlainName(name) ? name : null;
  }

  /** The names in [folder]'s list of installed files; none where there is no list. */
  public static List<string> ListedFiles(string folder) {
    List<string> names = new List<string>();
    string file = Path.Combine(folder, Manifest);
    if (!File.Exists(file)) return names;
    foreach (string line in File.ReadAllLines(file)) {
      string name = line.Trim();
      if (PlainName(name) && !Has(names, name) && !Same(name, Manifest)) names.Add(name);
    }
    return names;
  }

  /** What an uninstall removes from [folder]: what the list says, or what setup is known to install. */
  public static List<string> FilesToRemove(string folder) {
    List<string> names = ListedFiles(folder);
    return names.Count > 0 ? names : new List<string>(KnownFiles);
  }

  public static bool Has(List<string> names, string name) {
    return names.Exists(each => Same(each, name));
  }

  public static bool Same(string a, string b) {
    return string.Equals(a, b, StringComparison.OrdinalIgnoreCase);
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
    Icon = Setup.Art("stormlight.ico", stream => new Icon(stream, 64, 64)) ?? Icon.ExtractAssociatedIcon(Application.ExecutablePath);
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

    Image name = Setup.Art("setup-name.png", stream => Image.FromStream(stream));
    if (name != null) {
      PictureBox title = new PictureBox();
      title.Image = name;
      title.SizeMode = PictureBoxSizeMode.Zoom;
      title.SetBounds(98, 24, 34 * name.Width / name.Height, 34);
      Controls.Add(title);
    } else {
      Label title = Setup.Text(AppVersion.Name, 20f, Setup.Gold, true);
      title.SetBounds(96, 22, 420, 40);
      Controls.Add(title);
    }
    Label line = Setup.Text((AppVersion.Test ? "A test build, beside the real one. Version " : "Your Plex library in a virtual cinema. Version ") + Setup.Version + ".", 10f, Setup.Muted, false);
    line.SetBounds(98, 60, 440, 24);
    Controls.Add(line);

    Label where = Setup.Text("Install in", 10f, Color.White, true);
    where.SetBounds(28, 108, 200, 22);
    Controls.Add(where);
    folder.Text = ExistingFolder() ?? Previous.Renamed(Previous.Folder()) ?? Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"Programs\" + AppVersion.Name);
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
    Option(startup, AppVersion.Test ? "Start with Windows, by the clock" : "Start with Windows, by the clock (passes friends on to your Quest's rooms)", !AppVersion.Test, 210);
    Option(open, "Open " + AppVersion.Name + " when setup finishes", true, 240);
    if (extra > 0) {
      Option(steam, "Add it to Steam, with its artwork", !AppVersion.Test, 270);
      Option(vrLibrary, "Also list it in SteamVR's library (Steam then tags it as VR)", true, 300);
      vrLibrary.Left = 52;
      vrLibrary.Width = 480;
      steam.CheckedChanged += delegate { vrLibrary.Enabled = steam.Checked; };
      vrLibrary.Enabled = steam.Checked;
    }

    progress.SetBounds(28, 290 + extra, 504, 10);
    progress.Visible = false;
    Controls.Add(progress);
    status = Setup.Text(SteamLibrary.Installed
        ? "About 300 MB. Besides this folder, only your Start menu and, if you choose, Steam's library are changed."
        : "About 300 MB. Nothing outside this folder and your Start menu is changed.", 9.5f, Setup.Muted, false);
    status.SetBounds(28, 306 + extra, 504, 40);
    Controls.Add(status);

    install = Setup.GoldButton(ExistingFolder() != null || Previous.Folder() != null ? "Update" : "Install", true);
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
      dialog.Description = "Choose where " + AppVersion.Name + " goes. A \"" + AppVersion.Name + "\" folder is made inside it.";
      if (dialog.ShowDialog(this) == DialogResult.OK) folder.Text = Path.Combine(dialog.SelectedPath, AppVersion.Name);
    }
  }

  void Install() {
    if (finished) {
      Close();
      return;
    }
    string target = folder.Text.Trim();
    if (target.Length == 0) return;
    // A folder with other things in it (Documents, a games folder) gets StormLight in a folder of
    // its own inside, as Browse does, so nothing of theirs is replaced now or removed on uninstall.
    bool moved = false;
    if (Setup.HoldsOtherThings(target)) {
      target = Path.Combine(target, Setup.Name);
      folder.Text = target;
      moved = true;
      if (Setup.HoldsOtherThings(target)) {
        status.Text = "That folder has other things in it. Choose an empty folder, or one " + AppVersion.Name + " is already in.";
        return;
      }
    }
    bool desktopLink = desktop.Checked, atStartup = startup.Checked, openAfter = open.Checked;
    bool toSteam = steam.Checked && SteamLibrary.Installed;
    bool inVrLibrary = vrLibrary.Checked;
    steamVr = inVrLibrary;
    foreach (Control control in Controls) if (control is CheckBox || control is Button || control is TextBox) control.Enabled = false;
    progress.Visible = true;
    status.Text = moved ? "That folder has other things in it, so " + AppVersion.Name + " goes in its own folder inside. Installing…" : "Installing…";
    Thread worker = new Thread(delegate() {
      try {
        string previous = Previous.Folder();
        Copy(target);
        Finish(target, desktopLink, atStartup);
        Replace(previous, target, toSteam);
        string steamProblem = null;
        if (toSteam) {
          try {
            SteamLibrary.Add(Path.Combine(target, Setup.Exe), inVrLibrary);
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
    // Install() has already turned away a folder with other people's things in it; checked again
    // here so nothing below can ever run on one.
    if (Setup.HoldsOtherThings(target)) throw new IOException("That folder has other things in it.");
    if (Setup.IsInstall(target)) {
      // An update. Nothing is stopped or cleared in a folder that isn't StormLight's already.
      Setup.StopRunning(target);
      // The program under its old name: the shortcuts, Steam and the Run entry are all pointed at the new one below.
      string old = Path.Combine(target, Previous.Exe);
      if (File.Exists(old)) File.Delete(old);
      // Old jars, runtime and browser files would linger next to new ones, and Java loads every jar it finds.
      foreach (string part in new string[] { "lib", "runtime", "native", "jcef" }) {
        string path = Path.Combine(target, part);
        if (Directory.Exists(path)) Directory.Delete(path, true);
      }
    }
    Directory.CreateDirectory(target);
    string root = Path.GetFullPath(target).TrimEnd('\\') + "\\";
    using (Stream stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("app.zip"))
    using (ZipArchive zip = new ZipArchive(stream, ZipArchiveMode.Read)) {
      // The list of what goes in, written first: uninstall removes these and nothing else. Names
      // an earlier version listed stay on it, so what that version left is still removed.
      List<string> names = Setup.ListedFiles(target);
      foreach (ZipArchiveEntry entry in zip.Entries) {
        string top = Setup.TopName(entry.FullName);
        if (top != null && !Setup.Has(names, top) && !Setup.Same(top, Setup.Manifest)) names.Add(top);
      }
      if (!Setup.Has(names, "uninstall.exe")) names.Add("uninstall.exe");
      File.WriteAllLines(Path.Combine(target, Setup.Manifest), names.ToArray());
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
    string exe = Path.Combine(target, Setup.Exe);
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

  /** StormLight is in [target]: a copy from before it had this name, in [previous] or null, gives it its settings and goes. */
  static void Replace(string previous, string target, bool toSteam) {
    bool elsewhere = previous != null && Setup.IsInstall(previous)
        && !Setup.Same(Path.GetFullPath(previous).TrimEnd('\\'), Path.GetFullPath(target).TrimEnd('\\'));
    if (elsewhere) Setup.StopRunning(previous);
    try {
      Previous.MoveData(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData));
    } catch (Exception) {
      // Something still has a file in there open: StormLight.exe moves it as it starts.
    }
    Previous.Forget();
    if (!elsewhere) return;
    try {
      if (!toSteam) SteamLibrary.Remove(previous); // Its entry would start a program that's gone.
      Uninstaller.RemoveFiles(previous);
    } catch (Exception) {
      // A file in use there. StormLight is installed and works without it going.
    }
  }

  void Done(string target, bool openAfter, bool toSteam, string steamProblem) {
    progress.Value = 100;
    status.Text = AppVersion.Name + " is installed. It's in your Start menu, and lives by the clock while it runs.";
    install.Text = "Close";
    install.Enabled = true;
    finished = true;
    installedIn = target;
    openNow.Visible = true;
    AcceptButton = openNow;
    if (steamProblem != null) {
      MessageBox.Show(this, AppVersion.Name + " is installed, but it couldn't be added to Steam: " + steamProblem +
          "\n\nYou can add it yourself with Add a Non-Steam Game, with --play as its launch option.",
          AppVersion.Name + " setup", MessageBoxButtons.OK, MessageBoxIcon.Warning);
    } else if (toSteam && SteamLibrary.Running) {
      // Steam reads its library only as it starts.
      if (MessageBox.Show(this, AppVersion.Name + " is in your Steam library now, but Steam is open and won't show it until it restarts." +
              "\n\nRestart Steam now?", AppVersion.Name + " setup", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes) {
        string exe = Path.Combine(target, Setup.Exe);
        bool vr = steamVr;
        steamRestart = new Thread(delegate() { SteamLibrary.Restart(delegate { SteamLibrary.Add(exe, vr); }); });
        steamRestart.IsBackground = false;
        steamRestart.Start();
      }
    }
    if (openAfter) OpenNow();
  }

  /**
   * Opens StormLight and closes setup. While Steam restarts, it waits for Steam to be back and
   * signed in first, so StormLight opens through Steam and Steam knows it's running.
   */
  void OpenNow() {
    string target = installedIn;
    if (target == null) return;
    openNow.Enabled = false;
    install.Enabled = false;
    Thread restart = steamRestart;
    if (restart != null && (restart.IsAlive || !SteamLibrary.Ready)) {
      status.Text = "Waiting for Steam to restart, then " + AppVersion.Name + " opens…";
    }
    Thread opener = new Thread(delegate() {
      if (restart != null) {
        restart.Join();
        SteamLibrary.WaitUntilReady(90);
      }
      BeginInvoke((MethodInvoker) delegate {
        ProcessStartInfo start = new ProcessStartInfo(Path.Combine(target, Setup.Exe));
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

/**
 * StormLight updating itself. Unlike an install there is nothing to choose: the shortcuts, Windows' start list,
 * Steam and the settings are as the viewer left them, and only the program's own files are changed. The new ones are
 * unpacked beside the old first and then swapped in, so whatever goes wrong there is a whole StormLight to open.
 */
class UpdateForm : Form {
  /** The new files as they're unpacked, and the old ones until the new are in. Both inside the install folder. */
  const string Fresh = "update-new", Before = "update-old";
  readonly string target;
  readonly int app;
  readonly ProgressBar progress = new ProgressBar();
  readonly Label status;
  bool working = true;
  public bool Worked;

  public UpdateForm(string target, int app) {
    this.target = Path.GetFullPath(target);
    this.app = app;
    Text = Setup.Name;
    Icon = Setup.Art("stormlight.ico", stream => new Icon(stream, 64, 64)) ?? Icon.ExtractAssociatedIcon(Application.ExecutablePath);
    FormBorderStyle = FormBorderStyle.FixedSingle;
    MaximizeBox = false;
    MinimizeBox = false;
    StartPosition = FormStartPosition.CenterScreen;
    BackColor = Setup.Background;
    AutoScaleMode = AutoScaleMode.Dpi;
    ClientSize = new Size(440, 110);
    Label title = Setup.Text("Updating " + AppVersion.Name + " to " + Setup.Version, 13f, Setup.Gold, true);
    title.SetBounds(24, 16, 400, 28);
    Controls.Add(title);
    progress.SetBounds(24, 54, 392, 10);
    Controls.Add(progress);
    status = Setup.Text("It opens again when it's done.", 9.5f, Setup.Muted, false);
    status.SetBounds(24, 74, 392, 24);
    Controls.Add(status);
    // Closing the window half way would leave the job half done.
    FormClosing += delegate(object sender, FormClosingEventArgs e) { if (working && e.CloseReason == CloseReason.UserClosing) e.Cancel = true; };
    Shown += delegate {
      Thread worker = new Thread(Work);
      worker.IsBackground = false;
      worker.Start();
    };
  }

  void Work() {
    string problem = null;
    try {
      Update();
      Worked = true;
    } catch (Exception e) {
      problem = e.Message;
    }
    BeginInvoke((MethodInvoker) delegate {
      if (problem != null) {
        MessageBox.Show(this, AppVersion.Name + " couldn't be updated: " + problem + "\n\nYou still have the version you had.",
            Setup.Name, MessageBoxButtons.OK, MessageBoxIcon.Warning);
      }
      string exe = Path.Combine(target, Setup.Exe);
      // A folder that isn't StormLight's has nothing in it to open.
      if (Setup.IsInstall(target) && File.Exists(exe)) {
        try {
          ProcessStartInfo start = new ProcessStartInfo(exe);
          start.WorkingDirectory = target;
          start.UseShellExecute = false;
          Process.Start(start);
        } catch (Exception) {
          // It's in the Start menu.
        }
      }
      working = false;
      Close();
    });
  }

  new void Update() {
    if (!File.Exists(Path.Combine(target, Setup.Exe))) throw new IOException("it isn't in " + target + ".");
    // The window is closing by itself, telling Plex where the film was left; it's given time to.
    if (app != 0) {
      try {
        using (Process window = Process.GetProcessById(app)) window.WaitForExit(20000);
      } catch (ArgumentException) {
        // Closed already.
      }
    }
    string fresh = Path.Combine(target, Fresh), before = Path.Combine(target, Before);
    Clear(fresh);
    List<string> names = new List<string>();
    try {
      Unpack(fresh, names);
      // The icon by the clock, and anything of StormLight's still open.
      Setup.StopRunning(target);
      Clear(before);
      Swap(fresh, before, names);
    } finally {
      TryClear(fresh);
    }
    TryClear(before);
    Register(names);
  }

  void Unpack(string fresh, List<string> names) {
    Directory.CreateDirectory(fresh);
    string root = fresh.TrimEnd('\\') + "\\";
    using (Stream stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("app.zip"))
    using (ZipArchive zip = new ZipArchive(stream, ZipArchiveMode.Read)) {
      int count = zip.Entries.Count, done = 0;
      foreach (ZipArchiveEntry entry in zip.Entries) {
        string path = Path.GetFullPath(Path.Combine(fresh, entry.FullName));
        string top = Setup.TopName(entry.FullName);
        if (top == null || !path.StartsWith(root, StringComparison.OrdinalIgnoreCase)) continue; // Never outside the folder.
        if (!Setup.Has(names, top)) names.Add(top);
        if (entry.FullName.EndsWith("/")) {
          Directory.CreateDirectory(path);
        } else {
          Directory.CreateDirectory(Path.GetDirectoryName(path));
          entry.ExtractToFile(path, true);
        }
        done++;
        if (done % 25 == 0 || done == count) {
          int percent = done * 95 / count;
          BeginInvoke((MethodInvoker) delegate { progress.Value = percent; });
        }
      }
    }
    if (!Setup.Has(names, Setup.Exe) || !Setup.Has(names, "runtime")) throw new IOException("the update isn't complete.");
  }

  /** Moves the old files out and the new ones in, or, if any of it fails, everything back where it was. */
  void Swap(string fresh, string before, List<string> names) {
    Directory.CreateDirectory(before);
    List<string[]> moved = new List<string[]>();
    try {
      foreach (string name in names) {
        string place = Path.Combine(target, name);
        if (!Directory.Exists(place) && !File.Exists(place)) continue;
        MoveTo(place, Path.Combine(before, name));
        moved.Add(new string[] { place, Path.Combine(before, name) });
      }
      foreach (string name in names) {
        MoveTo(Path.Combine(fresh, name), Path.Combine(target, name));
        moved.Add(new string[] { Path.Combine(fresh, name), Path.Combine(target, name) });
      }
    } catch (Exception) {
      moved.Reverse();
      foreach (string[] move in moved) MoveTo(move[1], move[0]);
      Directory.Delete(before, false); // Only if it is empty, as it is once everything is back.
      throw;
    }
  }

  /** A program that has only just stopped, or a virus scanner, can hold a file a little longer. */
  static void MoveTo(string from, string to) {
    for (int attempt = 0; ; attempt++) {
      try {
        if (Directory.Exists(from)) Directory.Move(from, to);
        else File.Move(from, to);
        return;
      } catch (Exception) {
        if (attempt >= 40) throw;
        Thread.Sleep(250);
      }
    }
  }

  static void Clear(string folder) {
    if (Directory.Exists(folder)) Directory.Delete(folder, true);
  }

  static void TryClear(string folder) {
    try { Clear(folder); } catch (Exception) { } // Cleared by the next update, or by uninstalling.
  }

  /**
   * For a StormLight that setup installed, brings the uninstaller, the list of its files and Windows' own list of
   * programs up to date. A copy unpacked from the zip has none of those, and gets none. The new version is in by
   * now, so nothing here may undo that.
   */
  void Register(List<string> names) {
    try {
      string uninstaller = Path.Combine(target, "uninstall.exe");
      if (!File.Exists(uninstaller)) return;
      List<string> listed = Setup.ListedFiles(target);
      foreach (string name in names) if (!Setup.Has(listed, name)) listed.Add(name);
      foreach (string name in new string[] { "uninstall.exe", Fresh, Before }) if (!Setup.Has(listed, name)) listed.Add(name);
      File.WriteAllLines(Path.Combine(target, Setup.Manifest), listed.ToArray());
      File.Copy(Application.ExecutablePath, uninstaller, true);
      using (RegistryKey key = Registry.CurrentUser.OpenSubKey(Setup.UninstallKey, true)) {
        if (key == null) return;
        string place = key.GetValue("InstallLocation") as string;
        // Only this copy's own entry.
        if (string.IsNullOrEmpty(place) || !Setup.Same(Path.GetFullPath(place).TrimEnd('\\'), target.TrimEnd('\\'))) return;
        key.SetValue("DisplayVersion", Setup.Version);
      }
    } catch (Exception) {
      // Only Windows' list says the old version, until the next one.
    }
  }
}

static class Uninstaller {
  /**
   * Deletes what setup put in [folder] and nothing else, then the folder itself if that left it
   * empty. The program, the uninstaller and the list go last, in that order: if a file is in use
   * and this stops part way, the folder still counts as an install and uninstalling again finishes.
   */
  public static void RemoveFiles(string folder) {
    List<string> last = new List<string> { Setup.Exe, Previous.Exe, "uninstall.exe" };
    foreach (string name in Setup.FilesToRemove(folder)) if (!Setup.Has(last, name)) Remove(Path.Combine(folder, name));
    foreach (string name in last) Remove(Path.Combine(folder, name));
    Remove(Path.Combine(folder, Setup.Manifest));
    if (Directory.GetFileSystemEntries(folder).Length == 0) Directory.Delete(folder, false);
  }

  static void Remove(string path) {
    if (Directory.Exists(path)) Directory.Delete(path, true);
    else if (File.Exists(path)) File.Delete(path);
  }

  public static bool Run(string folder) {
    if (MessageBox.Show("Remove " + AppVersion.Name + " from this PC?\n\nYour Plex sign-in and settings in AppData are kept, in case you install it again.",
            "Uninstall " + AppVersion.Name, MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) {
      return false;
    }
    try {
      // Checked before anything is stopped or deleted: a folder StormLight isn't in is left alone.
      if (Directory.Exists(folder) && Setup.IsInstall(folder)) {
        // Not from inside the folder, or Windows won't let it go.
        Environment.CurrentDirectory = Path.GetTempPath();
        Setup.StopRunning(folder);
        Thread.Sleep(500);
        RemoveFiles(folder);
      }
      if (File.Exists(Setup.StartMenuShortcut())) File.Delete(Setup.StartMenuShortcut());
      if (File.Exists(Setup.DesktopShortcut())) File.Delete(Setup.DesktopShortcut());
      using (RegistryKey run = Registry.CurrentUser.CreateSubKey(Setup.RunKey)) run.DeleteValue(Setup.Name, false);
      Registry.CurrentUser.DeleteSubKeyTree(Setup.UninstallKey, false);
      try { SteamLibrary.Remove(folder); } catch (Exception) { } // Steam's own list can be tidied by hand.
      MessageBox.Show(Directory.Exists(folder) && Setup.HoldsOtherThings(folder)
          ? AppVersion.Name + " has been removed. Other files in its folder were left where they are."
          : AppVersion.Name + " has been removed.", "Uninstall " + AppVersion.Name, MessageBoxButtons.OK, MessageBoxIcon.Information);
      return true;
    } catch (Exception e) {
      MessageBox.Show(AppVersion.Name + " couldn't be removed completely: " + e.Message + "\n\nQuit it from the tray and try again.",
          "Uninstall " + AppVersion.Name, MessageBoxButtons.OK, MessageBoxIcon.Warning);
      return false;
    }
  }
}
