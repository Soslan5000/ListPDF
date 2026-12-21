package io.github.soslan5000.listpdf;

import android.graphics.*;
import android.net.Uri;
import android.text.*;
import android.util.TypedValue;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import java.io.IOException;
import java.util.Arrays;

/** A screen is local to a source page. Only the source page and character offset persist. */
final class Reflow {
    static final int MIN=14,MAX=40,LAST=Integer.MAX_VALUE;
    private final Pages view;
    private final Reader host;
    private final TextPaint paint=new TextPaint(Paint.ANTI_ALIAS_FLAG|Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint marker=new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile int ticket;
    // Owned by Reader.analysis, including close().
    private PDDocument document;
    private Uri source;
    private StaticLayout layout;
    private FlowText content;
    private int left,top;
    private int[] starts;
    int screen;
    int anchor=-1;
    int size;
    boolean enabled,loading;
    boolean fallback;
    Reflow(Pages pages){
        view=pages;host=view.host;
        size=Math.max(MIN,Math.min(MAX,host.prefs.getInt("fontSp",22)));
        paint.setTypeface(Typeface.SERIF);
    }
    PDDocument document(Uri uri)throws IOException{
        if(document!=null&&!uri.equals(source))close();
        if(document==null){
            document=BookText.open(host,uri);
            source=uri;
        }
        return document;
    }
    private void close(){
        if(document!=null)try{document.close();}catch(IOException ignored){}
        document=null;source=null;
    }
    void release(){
        if(!host.analysis.isShutdown())host.analysis.execute(this::close);
    }
    void cancel(){
        ticket++;
        loading=fallback=false;
        layout=null;starts=null;content=null;screen=0;
    }
    void reset(boolean active,int character){
        cancel();release();enabled=active;anchor=character;
    }
    void load(int character){
        cancel();
        anchor=character;
        final int page=view.page,id=ticket;
        final Uri uri=host.active;
        loading=true;
        view.trim();view.invalidate();host.changed();
        host.analysis.execute(()->{
            if(ticket!=id)return;
            FlowText data=null;
            try{data=BookText.reflow(document(uri),page);}
            catch(Exception|LinkageError|OutOfMemoryError error){close();}
            final FlowText result=data;
            view.main.post(()->{
                if(ticket!=id||!enabled||page!=view.page||host.isDestroyed())return;
                display(result);
            });
        });
    }

    void display(FlowText data){
        loading=false;
        if(data==null||data.text.length()<8){
            fallback=true;anchor=0;view.offset=0;view.zoom=1;view.x=0;
        }else{
            content=data;
            if(anchor<0)anchor=content.atHeight(view.offset);
            layout();
        }
        host.changed();view.invalidate();
    }

    // First line of every screen, plus an exclusive sentinel. A line is never split.
    static int[] breaks(int[] tops,int available){
        int lines=tops.length-1;
        int[] cuts=new int[lines+1];
        int used=0;
        for(int p=0;p<lines;){
            cuts[used++]=p;
            int next=p+1;
            while(next<lines&&tops[next+1]-tops[p]<=available)next++;
            p=next;
        }
        cuts[used++]=lines;
        return Arrays.copyOf(cuts,used);
    }
    void layout(){
        if(!enabled||content==null||view.getWidth()<=0||view.getHeight()<=0)return;
        int width=view.getWidth(),height=view.getHeight();
        left=Math.min(host.dp(20),width/12);
        top=Math.min(host.dp(14),height/14);
        float pixels=TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,size,host.getResources().getDisplayMetrics());
        paint.setTextSize(pixels);
        String s=content.text;
        layout=StaticLayout.Builder.obtain(s,0,s.length(),paint,Math.max(1,width-2*left))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
            .setLineSpacing(0,1.18f).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build();
        int[] tops=new int[layout.getLineCount()+1];
        for(int i=0;i<tops.length;i++)tops[i]=layout.getLineTop(i);
        starts=breaks(tops,height-2*top);
        if(anchor==LAST){
            screen=starts.length-2;
            anchor=layout.getLineStart(starts[screen]);
        }else{
            anchor=Math.max(0,Math.min(anchor,s.length()-1));
            int line=layout.getLineForOffset(anchor);
            int found=Arrays.binarySearch(starts,line);
            screen=found>=0?found:-found-2;
        }
        sync();
    }
    private void sync(){
        view.offset=content.heightAt(anchor);
        view.invalidate();
        host.changed();
    }
    int screens(){return starts==null?0:starts.length-1;}
    int from(){return layout.getLineStart(starts[screen]);}
    int to(){return screen+1==screens()?content.text.length():layout.getLineStart(starts[screen+1]);}
    boolean turn(int direction){
        if(loading)return true;
        if(layout==null)return !fallback;
        int next=screen+direction;
        if(next<0||next>=screens())return false;
        screen=next;anchor=from();sync();return true;
    }
    String position(){
        if(loading)return "Подготовка…";
        return screens()==0?"Оригинал":"Экран "+(screen+1)+" / "+screens();
    }
    float fraction(){
        if(screens()==0)return 0;
        return screen==screens()-1?1:from()/(float)content.text.length();
    }
    boolean draw(Canvas canvas){
        if(!enabled||fallback)return false;
        canvas.drawColor(view.paper);
        if(host.theme==2)canvas.drawRect(0,0,view.getWidth(),view.getHeight(),view.texture);
        if(layout==null){view.label(canvas,"Подготовка текста…",view.getHeight()/2f);return true;}
        paint.setColor(view.ink);
        int startY=layout.getLineTop(starts[screen]),endY=layout.getLineTop(starts[screen+1]);
        canvas.save();
        canvas.translate(left,top-startY);
        canvas.clipRect(0,startY,layout.getWidth(),endY);
        layout.draw(canvas);
        canvas.restore();
        // Mark the original line after resizing, without changing the saved character.
        int line=layout.getLineForOffset(anchor);
        if(line>starts[screen]){
            marker.setColor(Reader.colors[host.theme][3]);
            float y=top+layout.getLineBaseline(line)-startY-paint.getTextSize()*.3f;
            canvas.drawCircle(left*.48f,y,host.dp(2),marker);
        }
        return true;
    }
}
