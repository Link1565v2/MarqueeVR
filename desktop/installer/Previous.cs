// The app's name until December 2026, and the only place it is still written: a PC with a copy from then has it in
// the names below, and the setup and StormLight.exe look for them to bring that copy, its settings and its Plex
// sign-in over. Once nobody has such a copy, this file and what uses it can go.
using System;
using System.IO;
using Microsoft.Win32;

static class Previous {
  public const string Name = "Marquee VR";
  public const string Exe = "MarqueeVR.exe";
  const string DataName = "MarqueeVR";
  const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\MarqueeVR";
  const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

  /** Where setup put that copy, or null if there is none. StormLight Test leaves it, and all below, to the real app. */
  public static string Folder() {
    if (AppVersion.Test) return null;
    using (RegistryKey key = Registry.CurrentUser.OpenSubKey(UninstallKey)) {
      string location = key == null ? null : key.GetValue("InstallLocation") as string;
      return string.IsNullOrEmpty(location) ? null : location;
    }
  }

  /** The folder for StormLight in place of [folder]: the one beside it, where [folder] has the old name. */
  public static string Renamed(string folder) {
    if (folder == null) return null;
    string path = folder.TrimEnd('\\');
    return string.Equals(Path.GetFileName(path), Name, StringComparison.OrdinalIgnoreCase)
        ? Path.Combine(Path.GetDirectoryName(path), "StormLight") : folder;
  }

  /** The settings and sign-ins, in [appData]. Moved once, and never over StormLight's own. */
  public static void MoveData(string appData) {
    if (AppVersion.Test) return;
    string old = Path.Combine(appData, DataName), now = Path.Combine(appData, "StormLight");
    if (Directory.Exists(old) && !Directory.Exists(now)) Directory.Move(old, now);
  }

  /** The shortcuts, Windows' start list and its list of programs. */
  public static void Forget() {
    if (AppVersion.Test) return;
    foreach (Environment.SpecialFolder place in new[] { Environment.SpecialFolder.Programs, Environment.SpecialFolder.DesktopDirectory }) {
      TryDelete(Path.Combine(Environment.GetFolderPath(place), Name + ".lnk"));
    }
    TryDelete(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Startup), Name + " rooms.cmd"));
    using (RegistryKey run = Registry.CurrentUser.CreateSubKey(RunKey)) run.DeleteValue(Name, false);
    Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, false);
  }

  static void TryDelete(string file) {
    try { if (File.Exists(file)) File.Delete(file); } catch (Exception) { }
  }
}
