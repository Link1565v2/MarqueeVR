// StormLight in Steam's library, as a non-Steam game that starts in VR.
// Steam keeps those in userdata\<account>\config\shortcuts.vdf, a small binary file of nested
// maps. Every field already there is kept as it was; only StormLight's entry is added or changed.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Drawing.Text;
using System.IO;
using System.Text;
using System.Threading;
using Microsoft.Win32;

static class SteamLibrary {
  const string Title = "StormLight";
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

  /** Adds StormLight to every account's library, or brings the entry already there up to date. */
  public static int Add(string exe, bool vrLibrary) {
    int changed = 0;
    foreach (string file in Files()) {
      uint id = AddTo(file, exe, vrLibrary);
      // The artwork is a nicety: the game is in the library without it.
      try { Artwork.Save(Path.Combine(Path.GetDirectoryName(file), "grid"), id); } catch (Exception) { }
      changed++;
    }
    return changed;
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
  public static uint AddTo(string file, string exe, bool vrLibrary) {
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
    Set(entry, 2, "OpenVR", vrLibrary ? 1 : 0);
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
    Process.Start(exe);
  }

  /** An entry made for StormLight: by this setup, or by hand with Add a Non-Steam Game. */
  static bool IsOurs(Node entry, string folder) {
    string exe = (Value(entry, "Exe") ?? Value(entry, "exe") ?? "").Trim('"');
    if (exe.Length == 0) return false;
    string file = Path.GetFileName(exe);
    if (!string.Equals(file, Setup.Exe, StringComparison.OrdinalIgnoreCase)
        && !string.Equals(file, Setup.OldExe, StringComparison.OrdinalIgnoreCase)) return false;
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
 * Pictures for Steam's library, drawn here rather than shipped: the cover, the wide capsule, the
 * banner across the top of the game's page, and the title laid over it. Steam finds them in the
 * account's grid folder by the game's id.
 */
static class Artwork {
  static readonly Color Dark = Color.FromArgb(0x1A, 0x14, 0x10);
  static readonly Color Gold = Color.FromArgb(0xF2, 0xC1, 0x4E);
  static readonly Color Curtain = Color.FromArgb(0x7A, 0x12, 0x18);

  public static void Save(string grid, uint id) {
    Directory.CreateDirectory(grid);
    Write(Path.Combine(grid, id + "p.png"), Scene(600, 900, true));
    Write(Path.Combine(grid, id + ".png"), Scene(920, 430, true));
    Write(Path.Combine(grid, id + "_hero.png"), Scene(1920, 620, false));
    Write(Path.Combine(grid, id + "_logo.png"), Logo(1280, 360));
  }

  public static void Delete(string grid, uint id) {
    foreach (string end in new string[] { "p.png", ".png", "_hero.png", "_logo.png" }) {
      string file = Path.Combine(grid, id + end);
      if (File.Exists(file)) File.Delete(file);
    }
  }

  static void Write(string file, Bitmap picture) {
    using (picture) picture.Save(file, ImageFormat.Png);
  }

  /** A cinema in the dark: a glowing screen between red curtains, a row of seats, and the title. */
  static Bitmap Scene(int width, int height, bool titled) {
    Bitmap picture = new Bitmap(width, height);
    using (Graphics g = Graphics.FromImage(picture)) {
      g.SmoothingMode = SmoothingMode.AntiAlias;
      g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
      g.Clear(Color.Black);
      float unit = Math.Min(width, height);
      // The screen, glowing warm, and its light falling into the room.
      RectangleF screen = new RectangleF(width * 0.18f, height * 0.1f, width * 0.64f, height * (titled && height > width ? 0.3f : 0.46f));
      using (GraphicsPath glow = new GraphicsPath()) {
        glow.AddEllipse(screen.X - screen.Width * 0.35f, screen.Y - screen.Height * 0.6f, screen.Width * 1.7f, screen.Height * 2.6f);
        using (PathGradientBrush light = new PathGradientBrush(glow)) {
          light.CenterColor = Color.FromArgb(150, 255, 214, 150);
          light.SurroundColors = new Color[] { Color.FromArgb(0, 0, 0, 0) };
          g.FillPath(light, glow);
        }
      }
      using (LinearGradientBrush face = new LinearGradientBrush(screen, Color.FromArgb(255, 252, 238), Color.FromArgb(236, 206, 150), 90f)) {
        g.FillRectangle(face, screen);
      }
      // Curtains either side: red cloth, with soft shadows between the folds.
      for (int side = 0; side < 2; side++) {
        float inner = side == 0 ? screen.Left - width * 0.04f : screen.Right + width * 0.04f;
        RectangleF cloth = side == 0 ? new RectangleF(0, 0, inner, height) : new RectangleF(inner, 0, width - inner, height);
        if (cloth.Width < 2) continue;
        using (SolidBrush red = new SolidBrush(Curtain)) g.FillRectangle(red, cloth);
        int folds = Math.Max(3, (int) (cloth.Width / (unit * 0.045f)));
        float step = cloth.Width / folds;
        for (int i = 0; i < folds; i++) {
          RectangleF fold = new RectangleF(cloth.X + i * step, 0, step + 1, height);
          using (LinearGradientBrush shadow = new LinearGradientBrush(fold, Color.FromArgb(150, 0, 0, 0), Color.FromArgb(0, 0, 0, 0), 0f)) {
            shadow.SetBlendTriangularShape(0.5f, 1f);
            shadow.WrapMode = WrapMode.TileFlipX;
            g.FillRectangle(shadow, fold);
          }
          using (Pen sheen = new Pen(Color.FromArgb(70, 255, 140, 140), Math.Max(1f, step * 0.12f))) {
            g.DrawLine(sheen, fold.X + step * 0.25f, 0, fold.X + step * 0.25f, height);
          }
        }
        // Darker towards the screen's light falling off, and at the far edge.
        RectangleF edge = side == 0 ? new RectangleF(inner - width * 0.03f, 0, width * 0.03f, height) : new RectangleF(inner, 0, width * 0.03f, height);
        using (LinearGradientBrush lip = new LinearGradientBrush(edge, Color.FromArgb(side == 0 ? 0 : 170, 0, 0, 0), Color.FromArgb(side == 0 ? 170 : 0, 0, 0, 0), 0f)) {
          g.FillRectangle(lip, edge);
        }
      }
      // The valance and its gold trim along the top.
      using (SolidBrush valance = new SolidBrush(Color.FromArgb(0x5A, 0x0A, 0x10))) g.FillRectangle(valance, 0, 0, width, height * 0.055f);
      using (Pen trim = new Pen(Gold, Math.Max(2f, unit * 0.008f))) g.DrawLine(trim, 0, height * 0.055f, width, height * 0.055f);
      // Rows of seats in silhouette, lit at the top by the screen.
      float floor = height * (titled ? 0.62f : 0.72f);
      using (LinearGradientBrush shade = new LinearGradientBrush(new RectangleF(0, floor - 2, width, height - floor + 2), Color.FromArgb(0, 0, 0, 0), Color.FromArgb(250, 6, 4, 3), 90f)) {
        g.FillRectangle(shade, 0, floor - height * 0.12f, width, height - floor + height * 0.12f);
      }
      for (int row = 0; row < 3; row++) {
        float seat = unit * (0.07f + row * 0.025f);
        float top = floor + row * seat * 0.9f;
        int alpha = 255;
        for (float x = -seat * (row % 2) * 0.5f; x < width + seat; x += seat * 1.08f) {
          using (GraphicsPath back = new GraphicsPath()) {
            back.AddArc(x, top, seat, seat * 0.7f, 180, 180);
            back.AddLine(x + seat, top + seat * 0.35f, x + seat, top + seat * 1.6f);
            back.AddLine(x, top + seat * 1.6f, x, top + seat * 0.35f);
            back.CloseFigure();
            using (SolidBrush dark = new SolidBrush(Color.FromArgb(alpha, 0x20, 0x08, 0x0A))) g.FillPath(dark, back);
            using (Pen rim = new Pen(Color.FromArgb(120, 255, 200, 140), Math.Max(1f, seat * 0.04f))) g.DrawArc(rim, x, top, seat, seat * 0.7f, 200, 140);
          }
        }
      }
      if (titled) {
        float size = Math.Min(width * 0.13f, height * 0.11f);
        RectangleF band = new RectangleF(0, height * (height > width ? 0.47f : 0.6f), width, size * 2.6f);
        using (SolidBrush plate = new SolidBrush(Color.FromArgb(215, Dark.R, Dark.G, Dark.B))) g.FillRectangle(plate, band);
        Bulbs(g, band, size * 0.12f);
        Title(g, band, size);
      }
    }
    return picture;
  }

  /** Marquee lights along the top and bottom of a band. */
  static void Bulbs(Graphics g, RectangleF band, float radius) {
    float gap = radius * 3.2f;
    foreach (float y in new float[] { band.Top + radius * 1.6f, band.Bottom - radius * 1.6f }) {
      for (float x = gap / 2; x < band.Width; x += gap) {
        using (SolidBrush halo = new SolidBrush(Color.FromArgb(60, 255, 210, 120))) g.FillEllipse(halo, x - radius * 2, y - radius * 2, radius * 4, radius * 4);
        using (SolidBrush bulb = new SolidBrush(Color.FromArgb(255, 244, 200))) g.FillEllipse(bulb, x - radius, y - radius, radius * 2, radius * 2);
      }
    }
  }

  static void Title(Graphics g, RectangleF band, float size) {
    using (Font big = new Font("Segoe UI", size, FontStyle.Bold, GraphicsUnit.Pixel))
    using (StringFormat middle = new StringFormat()) {
      middle.Alignment = StringAlignment.Center;
      middle.LineAlignment = StringAlignment.Center;
      RectangleF shadow = band;
      shadow.Offset(0, size * 0.05f);
      using (SolidBrush black = new SolidBrush(Color.FromArgb(160, 0, 0, 0))) g.DrawString("MARQUEE VR", big, black, shadow, middle);
      using (LinearGradientBrush gold = new LinearGradientBrush(band, Color.FromArgb(255, 226, 140), Color.FromArgb(214, 150, 40), 90f)) {
        g.DrawString("MARQUEE VR", big, gold, band, middle);
      }
    }
  }

  /** The title alone, on nothing, for Steam to lay over the banner. */
  static Bitmap Logo(int width, int height) {
    Bitmap picture = new Bitmap(width, height, PixelFormat.Format32bppArgb);
    using (Graphics g = Graphics.FromImage(picture)) {
      g.SmoothingMode = SmoothingMode.AntiAlias;
      g.TextRenderingHint = TextRenderingHint.AntiAliasGridFit;
      g.Clear(Color.Transparent);
      RectangleF band = new RectangleF(0, 0, width, height * 0.78f);
      Title(g, band, height * 0.42f);
      using (Font small = new Font("Segoe UI", height * 0.1f, FontStyle.Regular, GraphicsUnit.Pixel))
      using (StringFormat middle = new StringFormat()) {
        middle.Alignment = StringAlignment.Center;
        using (SolidBrush muted = new SolidBrush(Color.FromArgb(235, 0xE8, 0xDA, 0xC8))) {
          g.DrawString("Your Plex library in a virtual cinema", small, muted, new RectangleF(0, height * 0.74f, width, height * 0.26f), middle);
        }
      }
    }
    return picture;
  }
}
