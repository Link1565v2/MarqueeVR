// MarqueeVR.exe: starts Marquee VR by the clock (the tray), which opens the cinema.
// "--background" starts the tray alone, as Windows does at sign-in.
// "--play" opens the cinema as a game, from Steam or Virtual Desktop: with the headset, and
// MarqueeVR.exe keeps running until the cinema closes, so they can tell the game is on.
// Built by make-setup.ps1 with the C# compiler that comes with Windows.
using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows.Forms;

[assembly: AssemblyTitle("Marquee VR")]
[assembly: AssemblyProduct("Marquee VR")]
[assembly: AssemblyVersion("0.1.0.0")]
[assembly: AssemblyFileVersion("0.1.0.0")]

static class Launcher {
  [STAThread]
  static int Main(string[] args) {
    string folder = AppDomain.CurrentDomain.BaseDirectory;
    string java = Path.Combine(folder, @"runtime\bin\javaw.exe");
    if (!File.Exists(java)) {
      MessageBox.Show("Marquee VR is missing some of its files. Install it again to fix this.", "Marquee VR",
          MessageBoxButtons.OK, MessageBoxIcon.Error);
      return 1;
    }
    string data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MarqueeVR");
    Directory.CreateDirectory(data);
    bool background = Array.IndexOf(args, "--background") >= 0;
    bool play = Array.IndexOf(args, "--play") >= 0;
    string arguments =
        "-Xmx128m --enable-native-access=ALL-UNNAMED " +
        Quote("-Dmarquee.exe=" + Application.ExecutablePath) + " " +
        "-cp " + Quote(@"lib\*") + " app.marqueevr.desktop.RoomsKt " +
        (play ? "--play true " : "--open " + (background ? "false" : "true") + " ") +
        "--log " + Quote(Path.Combine(data, "tray-log.txt"));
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
      MessageBox.Show("Marquee VR couldn't start: " + e.Message, "Marquee VR", MessageBoxButtons.OK, MessageBoxIcon.Error);
      return 1;
    }
    return 0;
  }

  static string Quote(string text) {
    return "\"" + text + "\"";
  }
}
