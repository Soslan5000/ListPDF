using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

enum Paper { Original, Soft, Parchment, Night }

sealed partial class Pdf : IDisposable
{
    const string Lib="pdfium.dll";
    [DllImport(Lib)] static extern void FPDF_InitLibrary();
    [DllImport(Lib)] static extern void FPDF_DestroyLibrary();
    [DllImport(Lib)] static extern IntPtr FPDF_LoadDocument(byte[] path,IntPtr password);
    [DllImport(Lib)] static extern void FPDF_CloseDocument(IntPtr doc);
    [DllImport(Lib)] static extern int FPDF_GetPageCount(IntPtr doc);
    [DllImport(Lib)] static extern int FPDF_GetPageSizeByIndex(IntPtr doc,int page,out double w,out double h);
    [DllImport(Lib)] static extern IntPtr FPDF_LoadPage(IntPtr doc,int page);
    [DllImport(Lib)] static extern void FPDF_ClosePage(IntPtr page);
    [DllImport(Lib)] static extern IntPtr FPDFBitmap_CreateEx(int w,int h,int format,IntPtr data,int stride);
    [DllImport(Lib)] static extern void FPDFBitmap_Destroy(IntPtr bitmap);
    [DllImport(Lib)] static extern int FPDFBitmap_FillRect(IntPtr bitmap,int x,int y,int w,int h,uint color);
    [DllImport(Lib)] static extern void FPDF_RenderPageBitmap(IntPtr bitmap,IntPtr page,int x,int y,int width,int height,int rotation,int flags);
    [DllImport(Lib)] static extern IntPtr FPDFBookmark_GetFirstChild(IntPtr doc,IntPtr parent);
    [DllImport(Lib)] static extern IntPtr FPDFBookmark_GetNextSibling(IntPtr doc,IntPtr item);
    [DllImport(Lib)] static extern uint FPDFBookmark_GetTitle(IntPtr item,[Out] byte[] text,uint length);
    [DllImport(Lib)] static extern IntPtr FPDFBookmark_GetDest(IntPtr doc,IntPtr item);
    [DllImport(Lib)] static extern IntPtr FPDFBookmark_GetAction(IntPtr item);
    [DllImport(Lib)] static extern uint FPDFAction_GetType(IntPtr action);
    [DllImport(Lib)] static extern IntPtr FPDFAction_GetDest(IntPtr doc,IntPtr action);
    [DllImport(Lib)] static extern int FPDFDest_GetDestPageIndex(IntPtr doc,IntPtr dest);
    [DllImport(Lib)] static extern int FPDFDest_GetLocationInPage(IntPtr dest,out int hasX,out int hasY,
        out int hasZoom,out float x,out float y,out float zoom);
    [DllImport(Lib)] static extern uint FPDFDest_GetView(IntPtr dest,out uint count,[Out] float[] values);
    [DllImport(Lib)] static extern int FPDF_DeviceToPage(IntPtr page,int left,int top,int w,int h,
        int rotation,int x,int y,out double px,out double py);
    [DllImport(Lib)] static extern IntPtr FPDFLink_GetLinkAtPoint(IntPtr page,double x,double y);
    [DllImport(Lib)] static extern IntPtr FPDFLink_GetDest(IntPtr doc,IntPtr link);
    [DllImport(Lib)] static extern IntPtr FPDFLink_GetAction(IntPtr link);

    // PDFium requires serialized calls, including when switching tabs mid-render.
    static readonly object gate=new object();
    static int documents;
    readonly byte[] fileName;
    readonly HashSet<int> renderedPages=new HashSet<int>();
    IntPtr doc;
    public readonly int Count;
    public readonly bool HasContents;

    public Pdf(string path)
    {
        lock (gate) {
            if (documents==0) FPDF_InitLibrary();
            fileName=Encoding.UTF8.GetBytes(path+"\0");
            doc=FPDF_LoadDocument(fileName,IntPtr.Zero);
            if (doc==IntPtr.Zero) {
                if (documents==0) FPDF_DestroyLibrary();
                throw new InvalidDataException();
            }
            documents++;
            Count=FPDF_GetPageCount(doc);
            if (Count<1) { Dispose(); throw new InvalidDataException(); }
            HasContents=FPDFBookmark_GetFirstChild(doc,IntPtr.Zero)!=IntPtr.Zero;
        }
    }

    public sealed class Section
    {
        public string Title;
        public int Page=-1;
        public float? Top;
        public readonly List<Section> Children=new List<Section>();
    }

    public List<Section> Contents()
    {
        var list=new List<Section>();
        lock (gate) ReadSections(IntPtr.Zero,list,new HashSet<IntPtr>(),0);
        return list;
    }

    void ReadSections(IntPtr parent,List<Section> list,HashSet<IntPtr> seen,int depth)
    {
        if (depth>=48) return;
        for (IntPtr item=FPDFBookmark_GetFirstChild(doc,parent);
             item!=IntPtr.Zero && seen.Count<20000 && seen.Add(item);
             item=FPDFBookmark_GetNextSibling(doc,item)) {
            var section=new Section();
            uint length=FPDFBookmark_GetTitle(item,null,0);
            if (length>2 && length<=16384) {
                var bytes=new byte[length];
                FPDFBookmark_GetTitle(item,bytes,length);
                section.Title=Encoding.Unicode.GetString(bytes).TrimEnd('\0').Replace('\n',' ').Replace('\r',' ').Trim();
            }
            ReadDestination(section,FPDFBookmark_GetDest(doc,item),FPDFBookmark_GetAction(item));
            ReadSections(item,section.Children,seen,depth+1);
            if (section.Page<0 && section.Children.Count==0) continue;
            if (string.IsNullOrWhiteSpace(section.Title)) section.Title=section.Page<0?"Раздел":"Страница "+(section.Page+1);
            list.Add(section);
        }
    }

    // Only resolve local page destinations. External actions are never executed.
    void ReadDestination(Section section,IntPtr dest,IntPtr action)
    {
        if (dest==IntPtr.Zero && action!=IntPtr.Zero && FPDFAction_GetType(action)==1)
            dest=FPDFAction_GetDest(doc,action);
        if (dest==IntPtr.Zero) return;
        int page=FPDFDest_GetDestPageIndex(doc,dest);
        if (page<0 || page>=Count) return;
        section.Page=page;
        int hasX,hasY,hasZoom;
        float x,y,zoom;
        if (FPDFDest_GetLocationInPage(dest,out hasX,out hasY,out hasZoom,out x,out y,out zoom)!=0 && hasY!=0)
            section.Top=y;
        else {
            uint count;
            float[] values=new float[4];
            uint view=FPDFDest_GetView(dest,out count,values);
            if ((view==3 || view==7) && count>0) section.Top=values[0];
        }
    }

    public Section LinkAt(int page,Size size,int x,int y)
    {
        lock (gate) {
            IntPtr p=FPDF_LoadPage(doc,page);
            if (p==IntPtr.Zero) return null;
            try {
                double px,py;
                if (FPDF_DeviceToPage(p,0,0,size.Width,size.Height,0,x,y,out px,out py)==0) return null;
                IntPtr link=FPDFLink_GetLinkAtPoint(p,px,py);
                if (link==IntPtr.Zero) return null;
                var s=new Section();
                ReadDestination(s,FPDFLink_GetDest(doc,link),FPDFLink_GetAction(link));
                return s.Page>=0 ? s : null;
            } finally { FPDF_ClosePage(p); }
        }
    }

    public void Dispose()
    {
        lock (gate) {
            if (doc==IntPtr.Zero) return;
            FPDF_CloseDocument(doc);
            doc=IntPtr.Zero;
            if (--documents==0) FPDF_DestroyLibrary();
        }
    }

    public SizeF Measure(int page)
    {
        double w,h;
        lock (gate) {
            if (doc==IntPtr.Zero) throw new ObjectDisposedException("Pdf");
            if (FPDF_GetPageSizeByIndex(doc,page,out w,out h)==0) throw new InvalidDataException();
        }
        return new SizeF((float)(w*96/72),(float)(h*96/72));
    }

    // Decoded page resources can stay in the native cache until the document
    // closes. Renew the handle periodically, while holding the PDFium lock.
    void LimitRenderCache(int page)
    {
        if (!renderedPages.Add(page) || renderedPages.Count<=12) return;
        IntPtr fresh=FPDF_LoadDocument(fileName,IntPtr.Zero);
        if (fresh==IntPtr.Zero) return;
        if (FPDF_GetPageCount(fresh)!=Count) {
            FPDF_CloseDocument(fresh);
            return;
        }
        FPDF_CloseDocument(doc);
        doc=fresh;
        renderedPages.Clear();
        renderedPages.Add(page);
    }

    public Bitmap Render(int page,Size size,Rectangle part,Paper mode,bool forOcr=false)
    {
        int w=part.Width,h=part.Height;
        // The screen is opaque. Only Windows OCR needs a fourth byte per pixel.
        var bitmap=new Bitmap(w,h,forOcr?PixelFormat.Format32bppRgb:PixelFormat.Format24bppRgb);
        try {
            var pixels=bitmap.LockBits(new Rectangle(0,0,w,h),ImageLockMode.WriteOnly,bitmap.PixelFormat);
            try {
                lock (gate) {
                    if (doc==IntPtr.Zero) throw new ObjectDisposedException("Pdf");
                    LimitRenderCache(page);
                    IntPtr p=FPDF_LoadPage(doc,page);
                    if (p==IntPtr.Zero) throw new InvalidDataException();
                    try {
                        IntPtr surface=FPDFBitmap_CreateEx(w,h,forOcr?3:2,pixels.Scan0,pixels.Stride);
                        if (surface==IntPtr.Zero) throw new OutOfMemoryException();
                        try {
                            FPDFBitmap_FillRect(surface,0,0,w,h,0xffffffff);
                            // Draw annotations and limit the image cache on scanned pages.
                            FPDF_RenderPageBitmap(surface,p,-part.X,-part.Y,size.Width,size.Height,0,0x201);
                        } finally { FPDFBitmap_Destroy(surface); }
                    } finally { FPDF_ClosePage(p); }
                }
                if (mode!=Paper.Original) {
                    byte[] row=new byte[w*3];
                    for (int y=0;y<h;y++) {
                        IntPtr pos=pixels.Scan0+y*pixels.Stride;
                        Marshal.Copy(pos,row,0,row.Length);
                        Tint(row,0,part,y+part.Top,size,mode);
                        Marshal.Copy(row,0,pos,row.Length);
                    }
                }
            } finally { bitmap.UnlockBits(pixels); }
            return bitmap;
        } catch { bitmap.Dispose(); throw; }
    }
    static void Tint(byte[] b, int i, Rectangle part, int y, Size page, Paper mode)
    {
        int dy = Math.Min(y, page.Height-1-y);
        uint seed = (uint)(y*1103515245 + part.Left);
        int border = Math.Max(1,Math.Min(page.Width,page.Height)/21);
        for (int x=part.Left; x<part.Right; x++,i+=3) {
            int blue=b[i], green=b[i+1], red=b[i+2];
            if (mode == Paper.Soft) {
                b[i]=(byte)(29+blue*200/255);
                b[i+1]=(byte)(32+green*211/255);
                b[i+2]=(byte)(30+red*214/255);
            } else if (mode == Paper.Night) {
                b[i]=(byte)(207-blue*168/255);
                b[i+1]=(byte)(222-green*187/255);
                b[i+2]=(byte)(228-red*198/255);
            } else {
                // Subtle fibres and darker edges, anchored to the sheet while scrolling.
                seed = unchecked(seed*1664525 + 1013904223);
                int distance=Math.Min(dy,Math.Min(x,page.Width-1-x));
                int edge=Math.Max(0,border-distance)*16/border;
                int shade=edge+(int)(seed>>29)-3;
                b[i]=(byte)(23+blue*(164-shade)/255);
                b[i+1]=(byte)(34+green*(188-shade)/255);
                b[i+2]=(byte)(49+red*(193-shade)/255);
            }
        }
    }
}
