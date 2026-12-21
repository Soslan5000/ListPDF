using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows.Forms;

sealed partial class Reader : Form
{
    [STAThread]
    static void Main(string[] args)
    {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new Reader(args));
    }

    sealed class Tab
    {
        public string Path;
        public int Page;
        public double Offset, Pan, Zoom; // 0 = automatic, -1 = width, -2 = whole page
    }

    readonly List<Tab> tabs = new List<Tab>();
    Tab active;
    Pdf pdf;
    readonly Dictionary<int,SizeF> sizes = new Dictionary<int,SizeF>();
    Paper mode = Paper.Parchment;
    const string title = "Лист PDF";
    readonly string settings = Path.Combine(Application.StartupPath,"режим.txt");
    string error;
    volatile int version;
    bool full, closing;
    FormWindowState oldState;
    Rectangle oldBounds;
    float dpi;
    int U(double n) { return (int)Math.Round(n*dpi); }
    int W { get { return ClientSize.Width; } }
    int H { get { return ClientSize.Height; } }
    int TopY { get { return full || active==null ? 0 : U(88); } }
    int Gap { get { return U(15); } }
    int Area { get { return H-TopY; } }
    int Index { get { return tabs.IndexOf(active); } }
    static double Clamp(double v,double max) { return Math.Max(0,Math.Min(max,v)); }

    public Reader(string[] args)
    {
        AutoScaleMode=AutoScaleMode.None;
        using (var g=CreateGraphics()) dpi=g.DpiX/96f;
        Icon=Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        Text=title;
        StartPosition=FormStartPosition.CenterScreen;
        var screen=Screen.FromPoint(Cursor.Position).WorkingArea;
        MinimumSize=new Size(Math.Min(screen.Width,U(650)),Math.Min(screen.Height,U(448)));
        Size=new Size(Math.Min(screen.Width,U(1110)),Math.Min(screen.Height,U(860)));
        SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint |
                 ControlStyles.ResizeRedraw | ControlStyles.OptimizedDoubleBuffer,true);
        try {
            int n;
            if (int.TryParse(File.ReadAllText(settings),out n) && n>=0 && n<4) mode=(Paper)n;
        } catch (IOException) {} catch (UnauthorizedAccessException) {}
        SetupUI();
        AllowDrop=true;
        DragEnter += (s,e) => {
            if (e.Data.GetDataPresent(DataFormats.FileDrop) &&
                ((string[])e.Data.GetData(DataFormats.FileDrop)).Any(IsPdf)) {
                e.Effect=DragDropEffects.Copy; draggingFile=true; Invalidate();
            }
        };
        DragLeave += (s,e) => { draggingFile=false; Invalidate(); };
        DragDrop += (s,e) => {
            draggingFile=false; Invalidate();
            Open((string[])e.Data.GetData(DataFormats.FileDrop));
        };
        saveTimer.Tick += (s,e) => SaveSession();
        Shown += (s,e) => Restore(args);
        Resize += (s,e) => {
            if (WindowState==FormWindowState.Minimized) {
                ClearImages();
                textPages.Clear();
                BufferedGraphicsManager.Current.Invalidate();
            }
            else RefreshView();
        };
        FormClosed += (s,e) => {
            closing=true; version++; SaveSession(); saveTimer.Dispose(); Release(); tips.Dispose();
            foreach (var f in fonts) f.Dispose();
        };
    }

    static bool IsPdf(string path) { return path.EndsWith(".pdf",StringComparison.OrdinalIgnoreCase); }

    void Choose()
    {
        using (var d=new OpenFileDialog { Filter="Документы PDF|*.pdf",Multiselect=true,Title="Открыть PDF" })
            if (d.ShowDialog(this)==DialogResult.OK) Open(d.FileNames);
    }

    void Open(string[] paths)
    {
        Tab first=null;
        foreach (string path in paths.Where(IsPdf)) {
            string name=Path.GetFullPath(path);
            Tab tab=tabs.Find(t => SameFile(t,name));
            if (tab==null) {
                tab=recent.Find(t=>SameFile(t,name)) ?? new Tab { Path=name };
                recent.Remove(tab);
                tabs.Add(tab);
            }
            if (first==null) first=tab;
        }
        if (first!=null) SelectTab(first);
    }

    void Remove(Tab tab)
    {
        int index=tabs.IndexOf(tab);
        if (index<0) return;
        tabs.RemoveAt(index);
        Remember(tab);
        if (active==tab) SelectTab(tabs.Count==0 ? null : tabs[Math.Min(index,tabs.Count-1)]);
        else RefreshView();
    }

    void Release()
    {
        ClearSelection();
        HideContents();
        outline=null;
        generated=null;
        finding=false;
        ClearImages();
        sizes.Clear();
        if (pdf!=null && pdf!=rendering) pdf.Dispose();
        pdf=null;
    }

    async void SelectTab(Tab tab)
    {
        if (active==tab && error==null) { RefreshView(); return; }
        int token=++version;
        Release();
        active=tab; error=null;
        if (tab==null && full) ToggleFull();
        Text=tab==null ? title : Path.GetFileName(tab.Path)+"  —  "+title;
        RefreshView();
        if (tab==null) return;
        try {
            Pdf opened=await Task.Run(()=>new Pdf(tab.Path));
            if (token!=version) { opened.Dispose(); return; }
            pdf=opened;
            tab.Page=Math.Min(tab.Page,pdf.Count-1);
        } catch (Exception) {
            if (token!=version) return;
            error=File.Exists(tab.Path) ? "Файл повреждён или защищён паролем." : "Файл перемещён или недоступен.";
        }
        RefreshView();
        if (pdf!=null && !pdf.HasContents) FindContents(token,pdf);
    }

    void SetPaper(Paper paper)
    {
        mode=paper;
        try { File.WriteAllText(settings,((int)mode).ToString()); }
        catch (IOException) {} catch (UnauthorizedAccessException) {}
        ClearImages();
        RefreshView();
    }

    void ToggleFull()
    {
        if (!full && active==null) return;
        full=!full;
        if (full) {
            oldState=WindowState;
            oldBounds=oldState==FormWindowState.Normal ? Bounds : RestoreBounds;
            var monitor=Screen.FromControl(this);
            WindowState=FormWindowState.Normal;
            FormBorderStyle=FormBorderStyle.None;
            Bounds=monitor.Bounds;
        } else {
            FormBorderStyle=FormBorderStyle.Sizable;
            Bounds=oldBounds;
            WindowState=oldState;
        }
        RefreshView();
    }

    SizeF Natural(int n)
    {
        SizeF s;
        if (!sizes.TryGetValue(n,out s)) {
            s=pdf.Measure(n);
            if (!(s.Width>0 && s.Height>0)) throw new InvalidDataException();
            sizes[n]=s;
        }
        return s;
    }

    double ScaleFor(int n)
    {
        var s=Natural(n);
        double width=(W-U(48))/s.Width;
        if (active.Zoom==-2) return Math.Min(width,(Area-2*Gap)/s.Height);
        if (active.Zoom==-1) return width;
        if (active.Zoom==0) return Math.Min(width,U(884)/s.Width);
        return active.Zoom*dpi;
    }

    Size Dimensions(int n)
    {
        var s=Natural(n);
        double k=ScaleFor(n);
        return new Size(1+(int)Clamp(Math.Round(s.Width*k)-1,1000000),
                        1+(int)Clamp(Math.Round(s.Height*k)-1,1000000));
    }

    int Length(int n) { return Dimensions(n).Height+Gap; }
    bool Whole { get { return active.Zoom==-2; } }
    void Jump(int n)
    {
        if (pdf==null) return;
        active.Page=(int)Clamp(n,pdf.Count-1);
        active.Offset=active.Pan=0;
        RefreshView();
    }

    void ScrollBy(int delta)
    {
        if (pdf==null || delta==0) return;
        if (Whole) { Jump(active.Page+Math.Sign(delta)); return; }
        int n=active.Page;
        double y=active.Offset*Length(n)+delta;
        while (n>0 && y<0) y+=Length(--n);
        while (n<pdf.Count-1 && y>=Length(n)) { y-=Length(n); n++; }
        active.Page=n;
        active.Offset=Clamp(y/Length(n),1);
        RefreshView();
    }

    void ZoomTo(double value)
    {
        if (pdf==null) return;
        double midpoint=active.Offset+(Area/2.0-Gap)/Length(active.Page);
        active.Zoom=value;
        if (Whole) active.Offset=0;
        else active.Offset=Clamp(midpoint-(Area/2.0-Gap)/Length(active.Page),0.999);
        active.Pan=0;
        RefreshView();
    }

    void ZoomBy(double factor)
    {
        if (pdf!=null) ZoomTo(Math.Max(0.25,Math.Min(5,ScaleFor(active.Page)*factor/dpi)));
    }

    // A strip is only retained while it intersects the viewport.
    sealed class Strip {
        public int Page;
        public Size Size;
        public Rectangle Part, Screen;
        public Bitmap Image;
        public bool Failed;
    }
    List<Strip> visible=new List<Strip>();
    Pdf rendering;
    void ClearImages()
    {
        foreach (var t in visible) if (t.Image!=null) t.Image.Dispose();
        visible.Clear();
    }

    void LayoutPages()
    {
        var next=new List<Strip>();
        int n=active.Page;
        Size current=Dimensions(n);
        double maxPan=Math.Max(0,(current.Width-W+U(28))/2.0);
        active.Pan=Math.Max(-maxPan,Math.Min(maxPan,active.Pan));
        int y=TopY+Gap-(int)Math.Round(active.Offset*Length(n));
        if (Whole || (pdf.Count==1 && current.Height<Area-2*Gap)) y=TopY+(Area-current.Height)/2;
        else if (n==pdf.Count-1) {
            y=Math.Min(TopY+Gap,Math.Max(y,H-Gap-current.Height));
            active.Offset=(TopY+Gap-y)/(double)Length(n);
        }
        const int tileHeight=480, tileWidth=1280;
        for (; n<pdf.Count && y<H; n++) {
            Size size=Dimensions(n);
            int x=(W-size.Width)/2+(size.Width>W ? (int)active.Pan : 0);
            for (int j=Math.Max(0,TopY-y)/tileHeight*tileHeight; j<size.Height && y+j<H; j+=tileHeight)
            for (int i=Math.Max(0,-x)/tileWidth*tileWidth; i<size.Width && x+i<W; i+=tileWidth) {
                var part=new Rectangle(i,j,Math.Min(tileWidth,size.Width-i),Math.Min(tileHeight,size.Height-j));
                var t=visible.Find(v=>v.Page==n && v.Size==size && v.Part==part);
                if (t==null) t=new Strip { Page=n,Size=size,Part=part };
                t.Screen=new Rectangle(x+i,y+j,part.Width,part.Height);
                next.Add(t);
            }
            if (Whole) break;
            y+=size.Height+Gap;
        }
        foreach (var t in visible) if (t.Image!=null && !next.Contains(t)) t.Image.Dispose();
        visible=next;
        foreach (int page in textPages.Keys.ToArray())
            if (!visible.Exists(t=>t.Page==page)) textPages.Remove(page);
    }

    async void PaintNext()
    {
        if (rendering!=null || closing) return;
        while (pdf!=null) {
            var t=visible.Find(v=>v.Image==null && !v.Failed);
            if (t==null) return;
            rendering=pdf;
            Paper paper=mode;
            try {
                var result=await Task.Run(()=>rendering.Render(t.Page,t.Size,t.Part,paper));
                if (visible.Contains(t)) t.Image=result;
                else result.Dispose();
            } catch (Exception) { t.Failed=true; }
            if (rendering!=pdf) rendering.Dispose();
            rendering=null;
            if (closing) return;
            Invalidate(t.Screen);
        }
    }

    void RefreshView()
    {
        if (closing || H<=TopY || W<1 || WindowState==FormWindowState.Minimized) return;
        HideContents();
        if (pdf!=null) {
            try { LayoutPages(); }
            catch (Exception) { Release(); error="Не удалось прочитать страницу."; }
        }
        BuildButtons(); Invalidate(); PaintNext();
        saveTimer.Stop(); saveTimer.Start();
    }
}
