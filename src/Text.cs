using System;
using System.Collections.Generic;
using System.Drawing;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;

sealed partial class Pdf
{
    [StructLayout(LayoutKind.Sequential)]
    struct Box { public float Left,Top,Right,Bottom; }
    [DllImport(Lib)] static extern IntPtr FPDFText_LoadPage(IntPtr page);
    [DllImport(Lib)] static extern void FPDFText_ClosePage(IntPtr text);
    [DllImport(Lib)] static extern int FPDFText_CountChars(IntPtr text);
    [DllImport(Lib)] static extern uint FPDFText_GetUnicode(IntPtr text,int index);
    [DllImport(Lib)] static extern int FPDFText_GetLooseCharBox(IntPtr text,int index,out Box box);
    [DllImport(Lib)] static extern int FPDF_PageToDevice(IntPtr page,int left,int top,int w,int h,
        int rotation,double px,double py,out int x,out int y);

    public struct Glyph
    {
        public int Code;
        public RectangleF Bounds; // fractions of the displayed page, including its rotation
        public bool Space { get { return Code<=32 || Code==160; } }
        public string Value { get { return Code==2 ? "-" : char.ConvertFromUtf32(Code); } }
    }

    public Glyph[] TextAt(int number)
    {
        lock (gate) {
            if (doc==IntPtr.Zero) throw new ObjectDisposedException("Pdf");
            // PDFium retains text resources in the document even after closing
            // the text page. Isolate each extraction from the long-lived viewer.
            IntPtr reader=FPDF_LoadDocument(fileName,IntPtr.Zero);
            IntPtr p=IntPtr.Zero, text=IntPtr.Zero;
            try {
                p=FPDF_LoadPage(reader==IntPtr.Zero?doc:reader,number);
                if (p==IntPtr.Zero) return new Glyph[0];
                text=FPDFText_LoadPage(p);
                if (text==IntPtr.Zero) return new Glyph[0];
                int count=FPDFText_CountChars(text);
                var result=new Glyph[Math.Max(0,Math.Min(250000,count))];
                const int scale=100000;
                for (int i=0;i<result.Length;i++) {
                    int code=(int)FPDFText_GetUnicode(text,i);
                    if (code<=0 || code>0x10ffff || (code>=0xd800 && code<=0xdfff)) continue;
                    result[i].Code=code;
                    Box box; int x,y,x2,y2;
                    if (code==10 || code==13 || FPDFText_GetLooseCharBox(text,i,out box)==0) continue;
                    if (FPDF_PageToDevice(p,0,0,scale,scale,0,box.Left,box.Top,out x,out y)==0 ||
                        FPDF_PageToDevice(p,0,0,scale,scale,0,box.Right,box.Bottom,out x2,out y2)==0) continue;
                    result[i].Bounds=RectangleF.FromLTRB(Math.Min(x,x2)/(float)scale,Math.Min(y,y2)/(float)scale,
                        Math.Max(x,x2)/(float)scale,Math.Max(y,y2)/(float)scale);
                }
                return result;
            } finally {
                if (text!=IntPtr.Zero) FPDFText_ClosePage(text);
                if (p!=IntPtr.Zero) FPDF_ClosePage(p);
                if (reader!=IntPtr.Zero) FPDF_CloseDocument(reader);
            }
        }
    }
}

sealed partial class Reader
{
    struct Mark : IComparable<Mark>
    {
        public int Page,Index;
        public int CompareTo(Mark other) {
            return Page==other.Page ? Index.CompareTo(other.Index) : Page.CompareTo(other.Page);
        }
    }
    readonly Dictionary<int,Pdf.Glyph[]> textPages=new Dictionary<int,Pdf.Glyph[]>();
    Mark start,end;
    bool selecting,selected;
    Mark First { get { return start.CompareTo(end)<=0?start:end; } }
    Mark Last { get { return start.CompareTo(end)<=0?end:start; } }

    Pdf.Glyph[] ReadGlyphs(int n)
    {
        var data=pdf.TextAt(n);
        if (data.Length==0) {
            try { data=Task.Run(()=>AutoContents.Recognize(pdf,n)).GetAwaiter().GetResult(); }
            catch (Exception) {}
        }
        return data;
    }

    Pdf.Glyph[] Glyphs(int n)
    {
        Pdf.Glyph[] glyphs;
        if (!textPages.TryGetValue(n,out glyphs)) {
            glyphs=ReadGlyphs(n);
            textPages[n]=glyphs;
        }
        return glyphs;
    }

    void ClearSelection()
    {
        selecting=selected=false;
        textPages.Clear(); Invalidate();
    }

    bool FindText(Point pos,bool dragging,out Mark mark)
    {
        mark=new Mark();
        Strip tile=visible.Find(t=>t.Screen.Contains(pos));
        if (tile==null && dragging) {
            int min=int.MaxValue;
            foreach (var t in visible) {
                int distance=Math.Max(0,Math.Max(t.Screen.Top-pos.Y,pos.Y-t.Screen.Bottom));
                if (distance<min) { tile=t; min=distance; }
            }
        }
        if (tile==null) return false;
        int x=pos.X-tile.Screen.X+tile.Part.X, y=pos.Y-tile.Screen.Y+tile.Part.Y;
        var glyphs=Glyphs(tile.Page);
        double best=dragging?double.MaxValue:U(7)*U(7);
        int index=-1;
        for (int i=0;i<glyphs.Length;i++) {
            var r=glyphs[i].Bounds;
            if (r.Width<=0 || r.Height<=0 || glyphs[i].Space) continue;
            double dx=Math.Max(0,Math.Max(r.Left*tile.Size.Width-x,x-r.Right*tile.Size.Width));
            double dy=Math.Max(0,Math.Max(r.Top*tile.Size.Height-y,y-r.Bottom*tile.Size.Height));
            double distance=dx*dx+dy*dy*(dragging?36:1);
            if (distance<best) { index=i; best=distance; if (distance==0) break; }
        }
        mark=new Mark {Page=tile.Page,Index=index};
        return index>=0;
    }

    void SelectWord(Mark word)
    {
        var glyphs=Glyphs(word.Page);
        start=end=word;
        while (start.Index>0 && !glyphs[start.Index-1].Space) start.Index--;
        while (end.Index+1<glyphs.Length && !glyphs[end.Index+1].Space) end.Index++;
        selected=true; linkStart=null; Invalidate();
    }

    string SelectedText()
    {
        if (!selected) return "";
        var result=new StringBuilder();
        for (int page=First.Page; page<=Last.Page; page++) {
            Pdf.Glyph[] glyphs;
            if (!textPages.TryGetValue(page,out glyphs)) glyphs=ReadGlyphs(page);
            int a=page==First.Page?First.Index:0, b=page==Last.Page?Last.Index:glyphs.Length-1;
            if (page>First.Page) result.AppendLine();
            for (int i=a;i<=b;i++) if (glyphs[i].Code!=0) result.Append(glyphs[i].Value);
        }
        return result.ToString().Trim();
    }

    void CopySelection()
    {
        string value=SelectedText();
        if (value.Length==0) return;
        try { Clipboard.SetText(value,TextDataFormat.UnicodeText); }
        catch (ExternalException) { tips.Show("Буфер обмена занят. Повторите Ctrl+C.",this,mouse,2500); }
    }

    void DrawSelection(Graphics g)
    {
        if (!selected) return;
        int previous=-1;
        using (var brush=new SolidBrush(Color.FromArgb(Dark?120:85,54,149,241))) {
            foreach (var t in visible) {
                if (t.Page==previous || t.Page<First.Page || t.Page>Last.Page) continue;
                previous=t.Page;
                var glyphs=Glyphs(t.Page);
                int a=t.Page==First.Page?First.Index:0, b=t.Page==Last.Page?Last.Index:glyphs.Length-1;
                RectangleF line=RectangleF.Empty;
                for (int i=a;i<=b;i++) {
                    RectangleF box=glyphs[i].Bounds;
                    if (box.Width<=0 || box.Height<=0 || glyphs[i].Space) continue;
                    var r=new RectangleF(t.Screen.X-t.Part.X+box.X*t.Size.Width,t.Screen.Y-t.Part.Y+box.Y*t.Size.Height,
                                         box.Width*t.Size.Width,box.Height*t.Size.Height);
                    if (!line.IsEmpty && (r.Top>=line.Bottom-1 || r.Bottom<=line.Top+1 || r.Left>line.Right+U(25))) {
                        g.FillRectangle(brush,line); line=RectangleF.Empty;
                    }
                    line=line.IsEmpty?r:RectangleF.Union(line,r);
                }
                if (!line.IsEmpty) g.FillRectangle(brush,line);
            }
        }
    }
}
