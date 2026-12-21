using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using Windows.Media.Ocr;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

// The PDF's text order may place all page numbers after all titles.
// Reconstruct the printed rows geometrically before looking for an index.
sealed class AutoContents
{
    sealed class Row {
        public string Text;
        public float Y,Height;
        public List<Pdf.Glyph> Letters=new List<Pdf.Glyph>();
    }
    sealed class Entry {
        public int Source,Number;
        public float Y1,Y2;
        public string Title;
    }
    readonly Pdf pdf;
    readonly List<Entry> entries=new List<Entry>();
    readonly List<Pdf.Section> headings=new List<Pdf.Section>();
    readonly Dictionary<int,int> offsets=new Dictionary<int,int>();
    readonly HashSet<int> examined=new HashSet<int>();
    readonly HashSet<string> seenHeaders=new HashSet<string>();
    const RegexOptions Ignore=RegexOptions.IgnoreCase | RegexOptions.CultureInvariant;
    static readonly Regex Toc=new Regex(@"^(оглавление|содержание|contents|table of contents)\b",Ignore);
    static readonly Regex Chapter=new Regex(@"^(глава|раздел|часть|chapter|part|section|книга|урок|приложение|appendix)\s+[\dа-яёa-z]+\b",Ignore);
    static readonly Regex Topic=new Regex(@"^(тема|topic|§|параграф|правило|совет)\s*\d+|^\d+\.\d+",Ignore);
    static readonly Regex Named=new Regex(@"^(введение|предисловие|об авторах|послесловие|заключение|литература|библиография|предметный указатель|список литературы|приложения|introduction|preface|index|conclusion|references|bibliography)\b",Ignore);
    static readonly Regex Target=new Regex(@"^(.{2,160}?)\s*[\s.…·_]{1,}(\d{1,5})$");
    static readonly Regex MarginNumber=new Regex(@"^(\d{1,5})(?:\s|$)|(?:^|\s)(\d{1,5})$");

    public AutoContents(Pdf source) { pdf=source; }

    static List<Row> Rows(Pdf.Glyph[] glyphs)
    {
        var rows=new List<Row>();
        Row row=null;
        foreach (var ch in glyphs.Where(c=>!c.Space && c.Bounds.Height>0 && c.Bounds.Width>0)
                 .OrderBy(c=>c.Bounds.Top+c.Bounds.Height/2)) {
            var box=ch.Bounds;
            float y=box.Top+box.Height/2;
            if (row==null || y-row.Y>Math.Max(row.Height,box.Height)*0.48f) {
                row=new Row { Y=y,Height=box.Height }; rows.Add(row);
            }
            row.Letters.Add(ch);
        }
        foreach (var r in rows) {
            var text=new StringBuilder();
            float right=0;
            foreach (var ch in r.Letters.OrderBy(c=>c.Bounds.X)) {
                if (text.Length>0 && ch.Bounds.X-right>r.Height*0.15f) text.Append(' ');
                text.Append(ch.Value);
                right=ch.Bounds.Right;
            }
            r.Text=text.ToString();
        }
        return rows;
    }

    // Use local OCR for likely contents pages or an explicit selection on a scan.
    public static Pdf.Glyph[] Recognize(Pdf document,int n)
    {
        var engine=OcrEngine.TryCreateFromUserProfileLanguages();
        if (engine==null) return new Pdf.Glyph[0];
        var s=document.Measure(n);
        double scale=1450.0/Math.Max(s.Width,s.Height);
        Size size=new Size(Math.Max(1,(int)(s.Width*scale)),Math.Max(1,(int)(s.Height*scale)));
        var bounds=new Rectangle(Point.Empty,size);
        using (var writer=new DataWriter()) {
            using (var image=document.Render(n,size,bounds,Paper.Original,true)) {
                var pixels=image.LockBits(bounds,ImageLockMode.ReadOnly,image.PixelFormat);
                try {
                    // Keep a small transfer buffer instead of a second managed
                    // copy of an entire scanned page on the large object heap.
                    int length=pixels.Stride*size.Height;
                    var data=new byte[Math.Min(65536,length)];
                    for (int pos=0;pos<length;pos+=data.Length) {
                        if (length-pos<data.Length) data=new byte[length-pos];
                        Marshal.Copy(pixels.Scan0+pos,data,0,data.Length);
                        writer.WriteBytes(data);
                    }
                } finally { image.UnlockBits(pixels); }
            }
            using (var source=SoftwareBitmap.CreateCopyFromBuffer(writer.DetachBuffer(),
                   BitmapPixelFormat.Bgra8,size.Width,size.Height,BitmapAlphaMode.Ignore))
            using (var wait=new ManualResetEventSlim()) {
                var op=engine.RecognizeAsync(source);
                op.Completed=(a,b)=>wait.Set();
                wait.Wait();
                var result=new List<Pdf.Glyph>();
                foreach (var line in op.GetResults().Lines) {
                    foreach (var word in line.Words) {
                        var r=word.BoundingRect;
                        float w=(float)r.Width/size.Width/word.Text.Length;
                        for (int i=0;i<word.Text.Length;i++)
                            result.Add(new Pdf.Glyph {Code=word.Text[i],Bounds=new RectangleF(
                                (float)r.X/size.Width+i*w,(float)r.Y/size.Height,w,(float)r.Height/size.Height)});
                        result.Add(new Pdf.Glyph {Code=32});
                    }
                    result.Add(new Pdf.Glyph {Code=13});
                    result.Add(new Pdf.Glyph {Code=10});
                }
                return result.ToArray();
            }
        }
    }

    int lastToc=-10;
    int offset;
    public Pdf.Section At(int source,float y)
    {
        foreach (var e in entries)
            if (e.Source==source && y>=e.Y1 && y<=e.Y2 && e.Number+offset>=0 && e.Number+offset<pdf.Count)
                return new Pdf.Section {Page=e.Number+offset};
        return null;
    }

    void Inspect(int n,bool allowOcr)
    {
        if (!examined.Add(n)) return;
        var glyphs=pdf.TextAt(n);
        bool scanned=allowOcr && glyphs.Length<8;
        if (scanned) {
            try { glyphs=Recognize(pdf,n); } catch (Exception) { return; }
        }
        var rows=Rows(glyphs);
        if (rows.Count==0) return;
        bool label=rows.Take(4).Any(r=>Toc.IsMatch(r.Text));
        var candidates=new List<Entry>();
        Row pending=null;
        foreach (var row in rows) {
            string title=row.Text;
            if (scanned) {
                title=Regex.Replace(title,@"(?<=\s)[зЗ](?=\d*$)","3");
                title=Regex.Replace(title,@"^(глава|тема|раздел) з(?=\.|\s)","$1 3",Ignore);
            }
            if (row.Y<0.09 || row.Y>0.91) {
                var m=MarginNumber.Match(title);
                if (m.Success && !Chapter.IsMatch(title)) {
                    int printed=int.Parse(m.Groups[1].Success?m.Groups[1].Value:m.Groups[2].Value);
                    int delta=n-printed;
                    if (printed>0 && Math.Abs(delta)<100 && printed<=pdf.Count) {
                        int votes; offsets.TryGetValue(delta,out votes); offsets[delta]=votes+1;
                    }
                }
            }
            var match=Target.Match(title);
            if (!match.Success || row.Y<0.047) {
                pending=Chapter.IsMatch(title) || Topic.IsMatch(title) ? row : null;
                continue;
            }
            int number=int.Parse(match.Groups[2].Value);
            title=match.Groups[1].Value.Trim(' ','.','·','…','_');
            float top=row.Y-row.Height*0.57f;
            if (pending!=null && row.Y-pending.Y<0.05 && !Chapter.IsMatch(title) && !Topic.IsMatch(title)) {
                title=pending.Text+" "+title;
                top=pending.Y-pending.Height*0.57f;
            }
            pending=null;
            if (number<1 || number>pdf.Count || !title.Any(char.IsLetter)) continue;
            title=Regex.Replace(title,@"(?<=[а-яё])r","г",Ignore);
            title=Regex.Replace(title,@"^(глава|тема|раздел) s(?=\.)","$1 5",Ignore);
            candidates.Add(new Entry { Source=n,Number=number,Title=title,Y1=top,Y2=row.Y+row.Height*0.57f });
        }
        int ordered=0;
        for (int i=1;i<candidates.Count;i++) if (candidates[i].Number>=candidates[i-1].Number) ordered++;
        bool structured=candidates.Count(c=>Chapter.IsMatch(c.Title) || Topic.IsMatch(c.Title))>=2;
        if ((label || n==lastToc+1 || structured) && candidates.Count>=2 &&
            ordered>=(candidates.Count-1)*0.70) {
            lastToc=n;
            entries.AddRange(candidates);
            return;
        }
        if (label) { lastToc=n; return; }
        foreach (var row in rows.Take(8)) {
            if (row.Y>0.48 || row.Text.Length>115 || !Chapter.IsMatch(row.Text)) continue;
            if (row.Y<0.065 && row.Height<0.021) continue;
            if (seenHeaders.Add(row.Text)) headings.Add(new Pdf.Section {Page=n,Title=row.Text});
            break;
        }
    }

    public List<Pdf.Section> Build(Func<bool> cancel)
    {
        int count=pdf.Count;
        for (int n=0;n<Math.Min(count,26);n++) {
            if (cancel()) return null;
            Inspect(n,n>0 && (n<16 || n<=lastToc+1));
            if (entries.Count>0 && n>lastToc+2) break;
        }
        if (entries.Count==0) {
            for (int n=Math.Max(0,count-12);n<count;n++) {
                if (cancel()) return null;
                Inspect(n,true);
            }
        }
        if (entries.Count==0) {
            for (int n=0;n<count;n++) {
                if (cancel()) return null;
                Inspect(n,false);
            }
            return headings.OrderBy(h=>h.Page).ToList();
        }
        var best=offsets.OrderByDescending(k=>k.Value).FirstOrDefault();
        offset=best.Value>=2?best.Key:-1;
        var result=new List<Pdf.Section>();
        var used=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        bool structured=entries.Count(e=>Chapter.IsMatch(e.Title) || Topic.IsMatch(e.Title))>=2;
        Pdf.Section chapter=null;
        foreach (var e in entries.OrderBy(e=>e.Number)) {
            int page=e.Number+offset;
            if (page<0 || page>=count) continue;
            bool sub=Topic.IsMatch(e.Title);
            if (structured && !sub && !Chapter.IsMatch(e.Title) && !Named.IsMatch(e.Title)) continue;
            if (!used.Add(page+" "+e.Title)) continue;
            var item=new Pdf.Section { Page=page,Title=e.Title };
            if (sub && chapter!=null) chapter.Children.Add(item);
            else {
                result.Add(item);
                chapter=Chapter.IsMatch(item.Title)?item:null;
            }
        }
        return result;
    }
}
