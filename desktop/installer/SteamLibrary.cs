// StormLight in Steam's library, as a non-Steam game that starts in VR.
// Steam keeps those in userdata\<account>\config\shortcuts.vdf, a small binary file of nested
// maps. Every field already there is kept as it was; only StormLight's entry is added or changed.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Microsoft.Win32;
using Microsoft.Win32.SafeHandles;

static class SteamLibrary {
  const string Title = "StormLight";
  /** The program Steam starts, and its name before StormLight was called that. */
  public const string Exe = "StormLight.exe";
  public const string OldExe = "MarqueeVR.exe";
  const string LaunchOptions = "--play";

  /** Steam's folder, or null where it isn't installed. */
  public static string SteamFolder() {
    using (RegistryKey key = Registry.CurrentUser.OpenSubKey(@"Software\Valve\Steam")) {
      string path = key == null ? null : key.GetValue("SteamPath") as string;
      return !string.IsNullOrEmpty(path) && Directory.Exists(path) ? path.Replace('/', '\\') : null;
    }
  }

  public static bool Installed { get { return SteamFolder() != null; } }

  public static bool Running { get { return Process.GetProcessesByName("steam").Length > 0; } }

  /** Steam is open and signed in, so it can start games. */
  public static bool Ready {
    get {
      using (RegistryKey key = Registry.CurrentUser.OpenSubKey(@"Software\Valve\Steam\ActiveProcess")) {
        object user = key == null ? null : key.GetValue("ActiveUser");
        object pid = key == null ? null : key.GetValue("pid");
        if (!(user is int) || (int) user == 0 || !(pid is int)) return false;
        // The Steam running now, not one that closed and left its details behind.
        foreach (Process steam in Process.GetProcessesByName("steam")) if (steam.Id == (int) pid) return true;
        return false;
      }
    }
  }

  /** Waits up to [seconds] for Steam to be open and signed in, and a moment more for it to settle. */
  public static void WaitUntilReady(int seconds) {
    for (int i = 0; i < seconds * 4 && !Ready; i++) Thread.Sleep(250);
    if (Ready) Thread.Sleep(4000);
  }

  /** The shortcuts file of each Steam account that has signed in on this PC. */
  static List<string> Files() {
    List<string> files = new List<string>();
    string steam = SteamFolder();
    string users = steam == null ? null : Path.Combine(steam, "userdata");
    if (users == null || !Directory.Exists(users)) return files;
    foreach (string account in Directory.GetDirectories(users)) {
      string config = Path.Combine(account, "config");
      if (Directory.Exists(config)) files.Add(Path.Combine(config, "shortcuts.vdf"));
    }
    return files;
  }

  /**
   * Adds StormLight to every account's library, or brings the entry already there up to date,
   * with its artwork. A null [vrLibrary] keeps an entry's choice as it is, and lists a new one.
   */
  public static int Add(string exe, bool? vrLibrary) {
    int changed = 0;
    foreach (string file in Files()) {
      string grid = Path.Combine(Path.GetDirectoryName(file), "grid");
      uint before = IdIn(file, Path.GetDirectoryName(exe));
      uint id = AddTo(file, exe, vrLibrary);
      // The artwork is a nicety: the game is in the library without it.
      try {
        // Under another name the game had another id, and its pictures would be left behind.
        if (before != 0 && before != id) Artwork.Delete(grid, before);
        Artwork.Save(grid, id);
      } catch (Exception) { }
      changed++;
    }
    return changed;
  }

  /** The id of the entry for the StormLight in [folder] in one account's file, or 0 without one. */
  static uint IdIn(string file, string folder) {
    try {
      if (!File.Exists(file)) return 0;
      Node entry = Shortcuts(Read(file)).Find(item => IsOurs(item, folder));
      Node id = entry == null ? null : Find(entry, "appid");
      return id != null && id.Type == 2 ? unchecked((uint) (int) id.Value) : 0;
    } catch (Exception) {
      return 0;
    }
  }

  /** Takes StormLight out of every account's library. */
  public static void Remove(string folder) {
    foreach (string file in Files()) RemoveFrom(file, folder);
  }

  /** Takes the entry out of one account's file, and leaves a file without it untouched. */
  public static void RemoveFrom(string file, string folder) {
    if (!File.Exists(file)) return;
    Node root = Read(file);
    List<Node> list = Shortcuts(root);
    List<Node> ours = list.FindAll(entry => IsOurs(entry, folder));
    if (ours.Count == 0) return;
    foreach (Node entry in ours) {
      Node id = Find(entry, "appid");
      if (id != null && id.Type == 2) Artwork.Delete(Path.Combine(Path.GetDirectoryName(file), "grid"), unchecked((uint) (int) id.Value));
    }
    list.RemoveAll(entry => IsOurs(entry, folder));
    for (int i = 0; i < list.Count; i++) list[i].Name = i.ToString();
    Save(file, root);
  }

  /** Adds or updates the entry in one account's file, and returns the game's id in Steam. */
  public static uint AddTo(string file, string exe, bool? vrLibrary) {
    Node root = File.Exists(file) ? Read(file) : new Node(0, "", new List<Node> { new Node(0, "shortcuts", new List<Node>()) });
    List<Node> list = Shortcuts(root);
    string folder = Path.GetDirectoryName(exe);
    Node entry = list.Find(item => IsOurs(item, folder));
    if (entry == null) {
      entry = new Node(0, list.Count.ToString(), new List<Node>());
      list.Add(entry);
    }
    string quoted = "\"" + exe + "\"";
    uint id = Crc32(quoted + Title) | 0x80000000;
    Set(entry, 2, "appid", unchecked((int) id));
    Set(entry, 1, "AppName", Title);
    Set(entry, 1, "Exe", quoted);
    Set(entry, 1, "StartDir", "\"" + folder + "\\\"");
    Set(entry, 1, "icon", quoted);
    Set(entry, 1, "ShortcutPath", null);
    Set(entry, 1, "LaunchOptions", LaunchOptions);
    Set(entry, 2, "IsHidden", null);
    Set(entry, 2, "AllowDesktopConfig", 1);
    Set(entry, 2, "AllowOverlay", 1);
    // "Include in VR Library": listed in SteamVR's library in the headset, though Steam then
    // calls it a VR game. StormLight works without a headset either way.
    Set(entry, 2, "OpenVR", vrLibrary.HasValue ? (object) (vrLibrary.Value ? 1 : 0) : Find(entry, "OpenVR") == null ? (object) 1 : null);
    Set(entry, 2, "Devkit", null);
    Set(entry, 1, "DevkitGameID", null);
    Set(entry, 2, "DevkitOverrideAppID", null);
    Set(entry, 2, "LastPlayTime", null);
    Set(entry, 1, "FlatpakAppID", null);
    if (Find(entry, "tags") == null) entry.Children.Add(new Node(0, "tags", new List<Node>()));
    Save(file, root);
    return id;
  }

  /**
   * Steam closes, [whileClosed] runs, and Steam opens again with its library read afresh. Steam
   * may write its own list as it closes, so the change is made again in between.
   */
  public static void Restart(Action whileClosed) {
    string steam = SteamFolder();
    if (steam == null) return;
    string exe = Path.Combine(steam, "steam.exe");
    Process.Start(exe, "-shutdown");
    for (int i = 0; i < 120 && Running; i++) Thread.Sleep(250);
    Thread.Sleep(1000);
    try { whileClosed(); } catch (Exception) { }
    // Games Steam starts see the same AppData as Steam does.
    if (PrivateAppData.Here) PrivateAppData.StartOutside(exe);
    else Process.Start(exe);
  }

  /** An entry made for StormLight: by this setup, or by hand with Add a Non-Steam Game. */
  static bool IsOurs(Node entry, string folder) {
    string exe = (Value(entry, "Exe") ?? Value(entry, "exe") ?? "").Trim('"');
    if (exe.Length == 0) return false;
    string file = Path.GetFileName(exe);
    if (!string.Equals(file, Exe, StringComparison.OrdinalIgnoreCase)
        && !string.Equals(file, OldExe, StringComparison.OrdinalIgnoreCase)) return false;
    return folder == null || string.Equals(Path.GetDirectoryName(exe).TrimEnd('\\'), folder.TrimEnd('\\'),
        StringComparison.OrdinalIgnoreCase) || Value(entry, "AppName") == Title;
  }

  // ---- The file ----

  /** A field: a map (type 0) of more fields, a string (1) or a whole number (2). */
  public class Node {
    public byte Type;
    public string Name;
    public object Value;
    public Node(byte type, string name, object value) { Type = type; Name = name; Value = value; }
    public List<Node> Children { get { return (List<Node>) Value; } }
  }

  static List<Node> Shortcuts(Node root) {
    Node list = Find(root, "shortcuts");
    if (list == null) {
      list = new Node(0, "shortcuts", new List<Node>());
      root.Children.Add(list);
    }
    return list.Children;
  }

  static Node Find(Node map, string name) {
    foreach (Node child in map.Children) {
      if (string.Equals(child.Name, name, StringComparison.OrdinalIgnoreCase)) return child;
    }
    return null;
  }

  static string Value(Node map, string name) {
    Node found = Find(map, name);
    return found != null && found.Type == 1 ? (string) found.Value : null;
  }

  /** Sets a field, keeping its place. A null value leaves one already there alone, else adds an empty one. */
  static void Set(Node map, byte type, string name, object value) {
    Node found = Find(map, name);
    if (found == null) {
      map.Children.Add(new Node(type, name, value ?? (type == 1 ? (object) "" : 0)));
    } else if (value != null) {
      found.Type = type;
      found.Value = value;
    }
  }

  public static Node Read(string file) {
    using (BinaryReader reader = new BinaryReader(File.OpenRead(file))) {
      return new Node(0, "", ReadMap(reader));
    }
  }

  static List<Node> ReadMap(BinaryReader reader) {
    List<Node> children = new List<Node>();
    while (reader.BaseStream.Position < reader.BaseStream.Length) {
      byte type = reader.ReadByte();
      if (type == 8) break;
      string name = ReadText(reader);
      switch (type) {
        case 0: children.Add(new Node(0, name, ReadMap(reader))); break;
        case 1: children.Add(new Node(1, name, ReadText(reader))); break;
        case 2: children.Add(new Node(2, name, reader.ReadInt32())); break;
        case 3: children.Add(new Node(3, name, reader.ReadSingle())); break;
        case 7: children.Add(new Node(7, name, reader.ReadUInt64())); break;
        default: throw new InvalidDataException("Steam's shortcuts file has a field this setup doesn't know.");
      }
    }
    return children;
  }

  static string ReadText(BinaryReader reader) {
    List<byte> bytes = new List<byte>();
    for (byte b = reader.ReadByte(); b != 0; b = reader.ReadByte()) bytes.Add(b);
    return Encoding.UTF8.GetString(bytes.ToArray());
  }

  /** Writes the file whole, after keeping the old one beside it, once, in case anything goes wrong. */
  static void Save(string file, Node root) {
    string backup = file + ".before-marquee";
    if (File.Exists(file) && !File.Exists(backup)) File.Copy(file, backup);
    string temporary = file + ".new";
    using (BinaryWriter writer = new BinaryWriter(File.Create(temporary))) {
      WriteMap(writer, root.Children);
    }
    if (File.Exists(file)) File.Replace(temporary, file, null);
    else File.Move(temporary, file);
  }

  static void WriteMap(BinaryWriter writer, List<Node> children) {
    foreach (Node child in children) {
      writer.Write(child.Type);
      WriteText(writer, child.Name);
      switch (child.Type) {
        // WriteMap ends the map itself. A second end here closed the list around it early, and
        // Steam then dropped every game after the first.
        case 0: WriteMap(writer, child.Children); break;
        case 1: WriteText(writer, (string) child.Value); break;
        case 2: writer.Write((int) child.Value); break;
        case 3: writer.Write((float) child.Value); break;
        case 7: writer.Write((ulong) child.Value); break;
      }
    }
    writer.Write((byte) 8);
  }

  static void WriteText(BinaryWriter writer, string text) {
    writer.Write(Encoding.UTF8.GetBytes(text));
    writer.Write((byte) 0);
  }

  static uint Crc32(string text) {
    uint crc = 0xFFFFFFFF;
    foreach (byte b in Encoding.UTF8.GetBytes(text)) {
      crc ^= b;
      for (int k = 0; k < 8; k++) crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xEDB88320 : crc >> 1;
    }
    return ~crc;
  }
}

/**
 * An app from the Microsoft Store (or packaged like one) gives whatever it starts a private copy
 * of AppData. StormLight started from there, or by a Steam restarted from there, would not find
 * its settings and sign-in, and would look as if an update had wiped them.
 */
static class PrivateAppData {
  [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
  static extern int GetFinalPathNameByHandle(SafeFileHandle file, StringBuilder path, int size, int flags);

  /** What this program writes in AppData goes to another app's private copy. */
  public static bool Here {
    get {
      try {
        string folder = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
        string probe = Path.Combine(folder, "stormlight-" + Guid.NewGuid().ToString("N") + ".tmp");
        // Where Windows really puts a new file; it is gone again as soon as it's closed.
        using (FileStream file = new FileStream(probe, FileMode.CreateNew, FileAccess.Write, FileShare.None, 16, FileOptions.DeleteOnClose)) {
          StringBuilder path = new StringBuilder(4096);
          int length = GetFinalPathNameByHandle(file.SafeFileHandle, path, path.Capacity, 0);
          return length > 0 && length < path.Capacity
              && path.ToString().IndexOf(@"\LocalCache\Roaming\", StringComparison.OrdinalIgnoreCase) >= 0;
        }
      } catch (Exception) {
        return false;
      }
    }
  }

  /** Has the Windows desktop start [exe], as a double click would, with the real AppData. */
  public static void StartOutside(string exe) {
    Process.Start(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "explorer.exe"), "\"" + exe + "\"");
  }
}

/**
 * Pictures for Steam's library: the cover, the wide capsule, the banner across the top of the
 * game's page, and the name laid over it. They are drawn by tools/MakeBrand.java into
 * desktop/installer/steam and built into this program. Steam finds them in the account's grid
 * folder by the game's id.
 */
static class Artwork {
  /** The picture built in under each name, and the ending Steam looks for. */
  static readonly string[][] Pictures = {
    new string[] { "steam-portrait.png", "p.png" },
    new string[] { "steam-wide.png", ".png" },
    new string[] { "steam-hero.png", "_hero.png" },
    new string[] { "steam-logo.png", "_logo.png" },
  };

  public static void Save(string grid, uint id) {
    Directory.CreateDirectory(grid);
    Assembly here = Assembly.GetExecutingAssembly();
    foreach (string[] picture in Pictures) {
      using (Stream from = here.GetManifestResourceStream(picture[0])) {
        if (from == null) continue;
        using (FileStream to = File.Create(Path.Combine(grid, id + picture[1]))) from.CopyTo(to);
      }
    }
  }

  public static void Delete(string grid, uint id) {
    foreach (string[] picture in Pictures) {
      string file = Path.Combine(grid, id + picture[1]);
      if (File.Exists(file)) File.Delete(file);
    }
  }
}
