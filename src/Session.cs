using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Windows.Forms;

sealed partial class Reader
{
    readonly List<Tab> recent = new List<Tab>();
    readonly Timer saveTimer = new Timer { Interval=1500 };
    string sessionFile = Path.Combine(Environment.GetFolderPath(
        Environment.SpecialFolder.LocalApplicationData),"ListPDF","session.tsv");

    static bool SameFile(Tab t,string path)
    {
        return String.Equals(t.Path,path,StringComparison.OrdinalIgnoreCase);
    }

    void Restore(string[] args)
    {
        Tab selected=null;
        var culture=CultureInfo.InvariantCulture;
        try {
            var seen=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (File.Exists(sessionFile)) foreach (string line in File.ReadLines(sessionFile)) {
                var f=line.Split('\t');
                if (f.Length!=6 || !IsPdf(f[5]) || !Path.IsPathRooted(f[5])) continue;
                var t=new Tab { Path=f[5] };
                if (!int.TryParse(f[1],out t.Page) || t.Page<0 ||
                    !double.TryParse(f[2],NumberStyles.Float,culture,out t.Offset) ||
                    !double.TryParse(f[3],NumberStyles.Float,culture,out t.Pan) ||
                    !double.TryParse(f[4],NumberStyles.Float,culture,out t.Zoom) ||
                    !(t.Offset>=0 && t.Offset<=1 && Math.Abs(t.Pan)<=1000000) ||
                    !(t.Zoom==-2 || t.Zoom==-1 || t.Zoom==0 || (t.Zoom>=0.25 && t.Zoom<=5)) ||
                    !seen.Add(t.Path)) continue;
                if ((f[0]=="active" || f[0]=="open") && File.Exists(t.Path)) {
                    tabs.Add(t);
                    if (f[0]=="active") selected=t;
                } else if (recent.Count<100) recent.Add(t);
            }
        } catch (IOException) {} catch (UnauthorizedAccessException) {} catch (ArgumentException) {}
        if (args.Any(IsPdf)) Open(args);
        else SelectTab(selected ?? tabs.FirstOrDefault());
    }

    void Remember(Tab tab)
    {
        recent.Insert(0,tab);
        if (recent.Count>100) recent.RemoveAt(100);
    }

    void SaveSession()
    {
        saveTimer.Stop();
        try {
            Directory.CreateDirectory(Path.GetDirectoryName(sessionFile));
            string temp=sessionFile+"."+System.Diagnostics.Process.GetCurrentProcess().Id+".tmp";
            using (var writer=new StreamWriter(temp)) {
                foreach (var t in tabs.Concat(recent)) {
                    string state=t==active ? "active" : recent.Contains(t) ? "closed" : "open";
                    writer.WriteLine(string.Format(CultureInfo.InvariantCulture,
                        "{0}\t{1}\t{2:R}\t{3:R}\t{4:R}\t{5}",state,t.Page,t.Offset,t.Pan,t.Zoom,t.Path));
                }
            }
            if (File.Exists(sessionFile)) File.Replace(temp,sessionFile,null);
            else File.Move(temp,sessionFile);
        } catch (IOException) {} catch (UnauthorizedAccessException) {}
    }
}
