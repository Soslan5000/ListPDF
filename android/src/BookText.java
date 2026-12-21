package io.github.soslan5000.listpdf;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.*;
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import com.tom_roush.pdfbox.text.*;
import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static io.github.soslan5000.listpdf.Chapters.Entry;

final class BookText {
    // Delay PDFTextStripper initialization until open() has registered APK assets.
    private static final class Rows extends PDFTextStripper {
        private final List<TextPosition> glyphs=new ArrayList<>();
        private Rows() throws IOException {setStartPage(0);setSortByPosition(true);}
        @Override protected void processTextPosition(TextPosition t){
            String s=t.getUnicode();
            if(s!=null&&!s.trim().isEmpty()&&glyphs.size()<30000)glyphs.add(t);
        }
        private static float center(TextPosition t){return t.getYDirAdj()-t.getHeightDir()/2;}
        // Column order in a scanned text layer often places page numbers far from their titles.
        List<String> lines(PDPage page,FlowText.Builder flow) throws IOException {
            glyphs.clear();
            if(page.hasContents())processPage(page);
            if(flow!=null&&glyphs.size()>=30000)throw new IOException("Complex page");
            glyphs.sort(Comparator.comparingDouble(Rows::center));
            List<String> lines=new ArrayList<>();
            for(int i=0;i<glyphs.size();){
                TextPosition first=glyphs.get(i);
                float h=Math.max(1,first.getHeightDir());
                int end=i+1;
                while(end<glyphs.size()&&center(glyphs.get(end))-center(first)<.54f*Math.max(h,glyphs.get(end).getHeightDir()))end++;
                List<TextPosition> row=glyphs.subList(i,end);
                row.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
                StringBuilder text=new StringBuilder();
                float right=-1;
                for(TextPosition t:row){
                    if(text.length()>0&&t.getXDirAdj()-right>.15f*h)text.append(' ');
                    text.append(t.getUnicode());
                    right=t.getXDirAdj()+t.getWidthDirAdj();
                }
                if(flow==null)lines.add(text.toString());
                else{
                    float width=Math.max(1,first.getPageWidth()),height=Math.max(1,first.getPageHeight());
                    flow.add(text.toString(),row.get(0).getXDirAdj()/width,right/width,
                        first.getYDirAdj()/height,h/height);
                }
                i=end;
            }
            glyphs.clear();
            return lines;
        }
        // Bypass PDFTextStripper's page counter. Only the single requested page is visited.
        @Override protected void writePage(){}
        @Override protected void writePageStart(){}
        @Override protected void writePageEnd(){}
    }
    static void outline(PDDocument doc,PDOutlineNode parent,int depth,List<Entry> out,
                        Set<Object> seen,BooleanSupplier cancel) throws IOException {
        if(parent==null||depth>12)return;
        for(PDOutlineItem it=parent.getFirstChild();it!=null;it=it.getNextSibling()){
            if(cancel.getAsBoolean()||seen.size()>=5000||!seen.add(it.getCOSObject()))return;
            try{
                PDPage dest=it.findDestinationPage(doc);
                int page=dest==null?-1:doc.getPages().indexOf(dest);
                if(page>=0&&it.getTitle()!=null)out.add(new Entry(it.getTitle(),page,depth));
            }catch(IOException|RuntimeException ignored){}
            outline(doc,it,depth+1,out,seen,cancel);
        }
    }
    static List<Entry> chapters(PDDocument doc,BooleanSupplier cancel) throws IOException{
        List<Entry> out=new ArrayList<>();
        outline(doc,doc.getDocumentCatalog().getDocumentOutline(),0,out,new HashSet<>(),cancel);
        if(out.size()>1||cancel.getAsBoolean())return out;
        Chapters scan=new Chapters(doc.getNumberOfPages());
        Rows reader=new Rows();
        int n=scan.count;
        int front=Math.min(26,n),back=Math.max(front,n-12);
        int[][] ranges={{0,front},{back,n},{front,back}};
        for(int[] range:ranges){
            for(int i=range[0];i<range[1];i++){
                if(cancel.getAsBoolean())return Collections.emptyList();
                try{scan.inspect(i,reader.lines(doc.getPage(i),null));}
                catch(IOException|RuntimeException ignored){}
                if(!scan.rows.isEmpty()&&i>scan.last+2)break;
            }
            if(!scan.rows.isEmpty())break;
        }
        List<Entry> detected=scan.result();
        return detected.isEmpty()?out:detected;
    }
    static PDDocument open(Context ctx,Uri uri) throws IOException{
        PDFBoxResourceLoader.init(ctx.getApplicationContext());
        try(InputStream stream=ctx.getContentResolver().openInputStream(uri)){
            if(stream==null)throw new IOException();
            return PDDocument.load(stream,MemoryUsageSetting.setupMixed(4L<<20).setTempDir(ctx.getCacheDir()));
        }
    }
    static FlowText reflow(PDDocument doc,int p)throws IOException{
        FlowText.Builder flow=new FlowText.Builder();
        new Rows().lines(doc.getPage(p),flow);
        return flow.finish();
    }
    static String text(PDDocument doc,int p)throws IOException{
        PDFTextStripper text=new PDFTextStripper();
        text.setStartPage(p+1);text.setEndPage(p+1);text.setSortByPosition(true);
        return text.getText(doc).trim();
    }
}
