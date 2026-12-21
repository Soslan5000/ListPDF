package io.github.soslan5000.listpdf;

import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.OverScroller;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** All descriptor/page operations are serialized. The UI queues only one raster job at a time. */
final class Pages extends View {
    final Reader host;
    final Reflow flow;
    final Handler main=new Handler(Looper.getMainLooper());
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    private PdfRenderer pdf;
    private volatile int generation;
    private boolean busy;
    private final Map<Integer,Bitmap> images=new HashMap<>();
    private final Map<Integer,Float> ratios=new HashMap<>();
    private final Set<Integer> errors=new HashSet<>();
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG), fill=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GestureDetector touch;
    private final ScaleGestureDetector scale;
    private final OverScroller fling;
    private final int gap;
    private int lastY;
    private boolean multi;
    private float touchX,touchY;
    float zoom=1,offset=0,x=0;
    int page,count;
    boolean feed;
    String message="";
    int paper,ink;
    final Paint texture=new Paint();
    Pages(Reader owner){
        super(owner);host=owner;gap=owner.dp(9);flow=new Reflow(this);
        fling=new OverScroller(owner);
        setContentDescription("Страницы книги. Удерживайте для выбора текста.");
        setOnClickListener(v->host.toggleBars());
        Bitmap grain=Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888);
        Random rand=new Random(123);
        for(int y=0;y<96;y++)for(int x=0;x<96;x++)
            grain.setPixel(x,y,Color.argb(rand.nextInt(11),92,50,14));
        texture.setShader(new BitmapShader(grain,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT));
        scale=new ScaleGestureDetector(owner,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            float font;
            public boolean onScaleBegin(ScaleGestureDetector detector){font=flow.size;return true;}
            public boolean onScale(ScaleGestureDetector d){
                if(flow.enabled){
                    font=clamp(font*d.getScaleFactor(),Reflow.MIN,Reflow.MAX);
                    setFont(Math.round(font));return true;
                }
                flow.anchor=-1;
                float old=zoom;
                float focus=d.getFocusY()-topPadding();
                float cy=offset*h(page)+focus;
                zoom=clamp(zoom*d.getScaleFactor(),1,5);
                x=(x+d.getFocusX())*zoom/old-d.getFocusX();
                offset=(cy*zoom/old-d.getFocusY()+topPadding())/h(page);
                move(0,0);return true;
            }
        });
        scale.setQuickScaleEnabled(false);
        touch=new GestureDetector(owner,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(android.view.MotionEvent e){return true;}
            public boolean onSingleTapUp(MotionEvent e){
                if(multi)return true;
                float f=e.getX()/getWidth();
                if(f<.3f)turn(-1);else if(f>.7f)turn(1);else performClick();
                return true;
            }
            public void onLongPress(MotionEvent e){
                if(!multi)host.extract(flow.enabled?page:hit(e.getY()));
            }
            public boolean onScroll(MotionEvent a,MotionEvent b,float dx,float dy){
                if(!flow.enabled&&!scale.isInProgress()&&!multi)move(dx,dy);
                return true;
            }
            public boolean onFling(MotionEvent a,MotionEvent b,float vx,float vy){
                if(multi||flow.enabled)return false;
                if(!feed&&zoom==1&&Math.abs(vx)>Math.abs(vy)&&Math.abs(vx)>400){
                    go(page+(vx<0?1:-1));return true;
                }
                lastY=0;
                fling.fling(0,0,0,(int)-vy,0,0,-getHeight()*6,getHeight()*6);
                postInvalidateOnAnimation();return true;
            }
        });
    }
    public boolean onTouchEvent(MotionEvent e){
        if(count==0)return false;
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            fling.forceFinished(true);multi=false;touchX=e.getX();touchY=e.getY();
        }
        if(e.getPointerCount()>1)multi=true;
        scale.onTouchEvent(e);touch.onTouchEvent(e);
        if(flow.enabled&&!multi&&e.getActionMasked()==MotionEvent.ACTION_UP){
            float dx=touchX-e.getX(),dy=touchY-e.getY();
            float distance=Math.abs(dx)>Math.abs(dy)?dx:dy;
            if(Math.abs(distance)>host.dp(48))turn(distance>0?1:-1);
        }
        return true;
    }
    public void computeScroll(){
        if(fling.computeScrollOffset()){
            int y=fling.getCurrY();move(0,y-lastY);lastY=y;postInvalidateOnAnimation();
        }
    }
    static float clamp(float a,float lo,float hi){return Math.min(hi,Math.max(lo,a));}
    float w(int i){
        float fit=feed&&!flow.enabled?getWidth():Math.min(getWidth(),getHeight()/ratio(i));
        return Math.max(1,fit*zoom);
    }
    float ratio(int i){return ratios.getOrDefault(i,ratios.getOrDefault(-1,1.414f));}
    float h(int i){return w(i)*ratio(i);}
    float topPadding(){return feed?0:Math.max(0,(getHeight()-h(page))/2);}
    int hit(float y){
        if(flow.enabled)return page;
        int p=page;float bottom=h(page)*(1-offset)+topPadding();
        while(feed&&p+1<count&&y>bottom+gap){p++;bottom+=gap+h(p);}
        return p;
    }
    void setFont(int value){
        value=Math.max(Reflow.MIN,Math.min(Reflow.MAX,value));
        if(value==flow.size)return;
        flow.size=value;flow.layout();host.changed();
    }
    void setMode(int which){
        if(count==0)return;
        fling.forceFinished(true);
        if(which==2){
            if(flow.enabled)return;
            flow.enabled=true;
            flow.load(flow.anchor);
        }else{
            if(flow.enabled){flow.cancel();flow.release();flow.enabled=false;}
            else if(feed==(which==1))return;
            feed=which==1;zoom=1;x=0;move(0,0);
        }
        host.changed();
    }
    void turn(int direction){
        if(count==0)return;
        if(flow.enabled&&flow.turn(direction))return;
        go(page+direction,direction<0?Reflow.LAST:0);
    }
    void go(int n){go(n,0);}
    private void go(int n,int character){
        if(n<0||n>=count)return;
        fling.forceFinished(true);page=n;offset=x=0;
        if(flow.enabled)flow.load(character);
        else{flow.anchor=-1;move(0,0);}
    }
    void move(float dx,float dy){
        if(count==0||flow.enabled)return;
        if(dy!=0)flow.anchor=-1;
        float pos=offset*h(page)+dy;
        if(feed){
            while(pos>=h(page)+gap&&page<count-1){pos-=h(page)+gap;page++;}
            while(pos<0&&page>0){page--;pos+=h(page)+gap;}
        }
        if(!feed||page==count-1)pos=Math.min(pos,Math.max(0,h(page)-getHeight()));
        offset=Math.max(0,pos)/h(page);
        x=clamp(x+dx,0,Math.max(0,w(page)-getWidth()));
        invalidate();host.changed();
    }
    @Override protected void onSizeChanged(int a,int b,int c,int d){
        if(a>0&&b>0){if(flow.enabled)flow.layout();else move(0,0);}
    }
    void setPaper(int bg,int fg,int theme){
        paper=bg;ink=fg;paint.setColorFilter(null);
        if(theme!=0){
            float[] m=new float[20];
            for(int i=0;i<3;i++){
                int shift=16-8*i, low=(fg>>shift)&255;
                m[i*5+4]=low;
                float k=(((bg>>shift)&255)-low)/255f;
                if(theme==3){m[i*5]=.299f*k;m[i*5+1]=.587f*k;m[i*5+2]=.114f*k;}
                else m[i*5+i]=k;
            }
            m[18]=1;paint.setColorFilter(new ColorMatrixColorFilter(m));
        }
        invalidate();
    }
    void closePdf(){if(pdf!=null){pdf.close();pdf=null;}}
    void open(Uri uri,int n,float at,float z,float horizontal){
        int gen=++generation;
        Uri key=uri==null?null:Catalog.key(uri);
        flow.reset(key!=null&&host.prefs.getBoolean("reflow"+key,false),
            key==null?-1:host.prefs.getInt("char"+key,-1));
        fling.forceFinished(true);images.clear();ratios.clear();errors.clear();busy=false;
        page=count=0;message=uri==null?"":"Открываю…";invalidate();
        worker.execute(()->{
            closePdf();
            if(uri==null||gen!=generation)return;
            ParcelFileDescriptor fd=null;
            try{
                fd=host.getContentResolver().openFileDescriptor(uri,"r");
                if(fd==null)throw new IOException();
                pdf=new PdfRenderer(fd);fd=null;
                int size=pdf.getPageCount();
                if(size<1)throw new IOException();
                int selected=Math.max(0,Math.min(size-1,n));
                float aspect;
                try(PdfRenderer.Page first=pdf.openPage(selected)){aspect=aspect(first);}
                main.post(()->{
                    if(gen!=generation)return;
                    ratios.put(-1,aspect);ratios.put(selected,aspect);
                    page=selected;count=size;offset=at;zoom=clamp(z,1,5);x=horizontal;
                    host.library.remember(uri);
                    message="";
                    if(flow.enabled)flow.load(flow.anchor);
                    else if(getWidth()>0)move(0,0);else host.changed();
                    invalidate();
                });
            }catch(Exception e){
                closePdf();
                if(fd!=null)try{fd.close();}catch(IOException ignored){}
                main.post(()->{
                    if(gen==generation){
                        message=e instanceof SecurityException?"Нет доступа или PDF защищён паролем":"Не удалось открыть PDF";
                        invalidate();host.failed(message);
                    }
                });
            }
        });
    }
    static float aspect(PdfRenderer.Page p){return clamp(p.getHeight()/(float)Math.max(1,p.getWidth()),.05f,20);}
    int pixels(int i){
        return Math.max(1,(int)Math.min(w(i),Math.sqrt(1900000/ratio(i))));
    }
    void load(int index){
        if(busy||errors.contains(index))return;
        busy=true;
        int gen=generation,width=pixels(index);
        worker.execute(()->{
            if(gen!=generation)return;
            Bitmap image=null;
            float aspect=1;
            try(PdfRenderer.Page p=pdf.openPage(index)){
                aspect=aspect(p);
                int widthPx=Math.min(width,Math.max(1,(int)Math.sqrt(1900000/aspect)));
                image=Bitmap.createBitmap(widthPx,Math.max(1,(int)(widthPx*aspect)),Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                p.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            }catch(Exception|OutOfMemoryError err){if(image!=null)image.recycle();image=null;}
            final Bitmap result=image;
            final float r=aspect;
            main.post(()->{
                if(gen!=generation){if(result!=null)result.recycle();return;}
                busy=false;
                if(result==null)errors.add(index);
                else{
                    ratios.put(index,r);
                    if(isShown()&&(!flow.enabled||flow.fallback)&&index>=page&&index<=hit(getHeight()))images.put(index,result);
                    else result.recycle();
                }
                invalidate();
            });
        });
    }
    void label(Canvas c,String s,float y){
        fill.setColor(ink);fill.setTextAlign(Paint.Align.CENTER);fill.setTextSize(host.dp(15));
        c.drawText(s,getWidth()/2f,y,fill);
    }
    @Override protected void onDraw(Canvas c){
        if(count==0){label(c,message,getHeight()/2f);return;}
        if(flow.draw(c))return;
        float y=topPadding()-offset*h(page);
        int last=hit(getHeight());
        images.keySet().removeIf(i->i<page||i>last);
        for(int i=page;i<=last;i++){
            float left=Math.max(0,(getWidth()-w(i))/2)-x;
            RectF rect=new RectF(left,y,left+w(i),y+h(i));
            fill.setColor(paper);c.drawRect(rect,fill);
            Bitmap bm=images.get(i);
            if(bm!=null)c.drawBitmap(bm,null,rect,paint);
            else label(c,errors.contains(i)?"Ошибка страницы "+(i+1):"·  "+(i+1)+"  ·",rect.centerY());
            if(host.theme==2){
                c.drawRect(rect,texture);
                fill.setShader(new LinearGradient(left,0,rect.right,0,
                    new int[]{0x22734816,0x00734816,0x00734816,0x1a734816},
                    new float[]{0,.05f,.95f,1},Shader.TileMode.CLAMP));
                c.drawRect(rect,fill);fill.setShader(null);
            }
            if(bm==null||(!scale.isInProgress()&&pixels(i)>bm.getWidth()*1.12f))load(i);
            y=rect.bottom+gap;
        }
    }
    void trim(){fling.forceFinished(true);images.clear();}
    void dispose(){
        generation++;flow.cancel();flow.release();images.clear();
        worker.execute(this::closePdf);worker.shutdown();
    }
}
