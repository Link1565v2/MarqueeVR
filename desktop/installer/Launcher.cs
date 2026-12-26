// StormLight.exe: starts StormLight by the clock (the tray), which opens the cinema.
// "--background" starts the tray alone, as Windows does at sign-in.
// "--play" opens the cinema as a game, from Steam or Virtual Desktop: with the headset, and
// StormLight.exe keeps running until the cinema closes, so they can tell the game is on.
// "--steam" puts StormLight back in Steam's library with its artwork, as the setup does; the
// app's Settings page runs it.
// Built by make-setup.ps1 with the C# compiler that comes with Windows.
using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows.Forms;

[assembly: AssemblyTitle(AppVersion.Name)]
[assembly: AssemblyProduct(AppVersion.Name)]

static class Launcher {
  [STAThread]
  static int Main(string[] args) {
    if (Array.IndexOf(args, "--steam") >= 0) return Steam();
    string folder = AppDomain.CurrentDomain.BaseDirectory;
    string java = Path.Combine(folder, @"runtime\bin\javaw.exe");
    if (!File.Exists(java)) {
      MessageBox.Show(AppVersion.Name + " is missing some of its files. Install it again to fix this.", AppVersion.Name,
          MessageBoxButtons.OK, MessageBoxIcon.Error);
      return 1;
    }
    // STORMLIGHT_DATA and STORMLIGHT_CONTROL give a copy being tested its own settings folder and port.
    string data = Environment.GetEnvironmentVariable("STORMLIGHT_DATA");
    string control = Environment.GetEnvironmentVariable("STORMLIGHT_CONTROL");
    int port;
    if (string.IsNullOrEmpty(data)) {
      string appData = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
      data = Path.Combine(appData, AppVersion.Name);
      try {
        Previous.MoveData(appData);
      } catch (Exception) {
        // Starting anyway would begin with empty settings, and those would then stay.
        MessageBox.Show("An older " + AppVersion.Name + " is still running and has your settings open. Quit it from its icon by the clock, then open " + AppVersion.Name + " again.",
            AppVersion.Name, MessageBoxButtons.OK, MessageBoxIcon.Information);
        return 1;
      }
    }
    Directory.CreateDirectory(data);
    bool background = Array.IndexOf(args, "--background") >= 0;
    bool play = Array.IndexOf(args, "--play") >= 0;
    string arguments =
        "-Xmx128m --enable-native-access=ALL-UNNAMED " +
        Quote("-Dstormlight.exe=" + Application.ExecutablePath) + " " +
        (AppVersion.Test ? "-Dstormlight.test=true " : "") +
        (int.TryParse(control, out port) ? "-Dstormlight.control=" + port + " " : "") +
        "-cp " + Quote(@"lib\*") + " app.stormlight.desktop.RoomsKt " +
        (play ? "--play true " : "--open " + (background ? "false" : "true") + " ") +
        "--data " + Quote(data) + " --log " + Quote(Path.Combine(data, "tray-log.txt"));
    ProcessStartInfo start = new ProcessStartInfo(java, arguments);
    start.WorkingDirectory = folder;
    start.UseShellExecute = false;
    try {
      Process started = Process.Start(start);
      if (play) {
        started.WaitForExit();
        return started.ExitCode;
      }
    } catch (Exception e) {
      MessageBox.Show(AppVersion.Name + " couldn't start: " + e.Message, AppVersion.Name, MessageBoxButtons.OK, MessageBoxIcon.Error);
      return 1;
    }
    return 0;
  }

  /** Adds StormLight to Steam again, or brings its entry and artwork up to date. */
  static int Steam() {
    const string title = AppVersion.Name;
    if (!SteamLibrary.Installed) {
      MessageBox.Show("Steam wasn't found on this PC.", title, MessageBoxButtons.OK, MessageBoxIcon.Information);
      return 1;
    }
    string exe = Application.ExecutablePath;
    try {
      if (SteamLibrary.Add(exe, null) == 0) {
        MessageBox.Show("Steam is installed, but nobody has signed in to it on this PC yet. Sign in to Steam, then try again.",
            title, MessageBoxButtons.OK, MessageBoxIcon.Information);
        return 1;
      }
    } catch (Exception e) {
      MessageBox.Show(AppVersion.Name + " couldn't be added to Steam: " + e.Message +
          "\n\nYou can add it yourself with Add a Non-Steam Game, with --play as its launch option.",
          title, MessageBoxButtons.OK, MessageBoxIcon.Warning);
      return 1;
    }
    if (!SteamLibrary.Running) {
      MessageBox.Show(AppVersion.Name + " is in your Steam library, with its artwork.", title, MessageBoxButtons.OK, MessageBoxIcon.Information);
      return 0;
    }
    // Steam reads its library only as it starts, and may write its own list back as it closes.
    if (MessageBox.Show(AppVersion.Name + " is in your Steam library, with its artwork, but Steam is open and won't show the change until it restarts." +
            "\n\nRestart Steam now? Anything playing through Steam should be closed first.",
            title, MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes) {
      SteamLibrary.Restart(delegate { SteamLibrary.Add(exe, null); });
    }
    return 0;
  }

  static string Quote(string text) {
    return "\"" + text + "\"";
  }
}
