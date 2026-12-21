package io.github.soslan5000.listpdf;

import android.app.*;
import android.os.*;
import android.content.*;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.net.Uri;
import android.text.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static io.github.soslan5000.listpdf.Chapters.Entry;

public final class Reader extends Activity {
    static final String[] styles={"Оригинал","Бумага","Пергамент","Ночь"};
    // Paper, ink, background, accent
    static final int[][] colors={
        {0xffffffff,0xff161b20,0xffdce0e2,0xff246354},
        {0xfff5f1e7,0xff292d2b,0xffdedbd1,0xff346557},
        {0xfff1dfb9,0xff382715,0xffcdb993,0xff804423},
        {0xff1e2328,0xffdddbcb,0xff121619,0xffa5d7c6}};
    final ArrayList<Uri> tabs=new ArrayList<>();
    final ExecutorService analysis=Executors.newSingleThreadExecutor();
    final Handler main=new Handler(Looper.getMainLooper());
    final Runnable saveLater=this::save;
    SharedPreferences prefs;
    Library library;
    Pages pages;
    LinearLayout root,top,foot,empty;
    TextView title,number,mode,chapters;
    Uri active;
    int theme;
    boolean hidden;
    volatile int task;
    List<Entry> index;
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    LinearLayout line(boolean vertical){
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        return row;
    }
    TextView label(String value,int size){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6),0,dp(6),0);return t;
    }
    TextView button(LinearLayout row,String value,String hint,int width,Runnable action){
        TextView t=label(value,14);
        t.setMinHeight(dp(48));t.setContentDescription(hint);t.setTooltipText(hint);
        t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);
        t.setOnClickListener(v->action.run());
        android.util.TypedValue attr=new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground,attr,true);
        t.setBackgroundResource(attr.resourceId);
        row.addView(t,new LinearLayout.LayoutParams(dp(width),-2,width==0?1:0));
        return t;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        prefs=getSharedPreferences("reader",MODE_PRIVATE);
        theme=prefs.getInt("theme",2);
        root=line(true);top=line(false);foot=line(false);
        root.addView(top,-1,-2);
        button(top,"☰","Библиотека",48,()->library.show()).setTextSize(21);
        title=button(top,"Лист PDF","Открытые вкладки",0,this::books);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);title.setPadding(0,0,0,0);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        chapters=button(top,"Главы","Оглавление и поиск",68,()->extract(-1));
        button(top,"Аа","Шрифт и цвет бумаги",48,this::palette).setTextSize(18);
        button(top,"+","Открыть PDF",48,this::choose).setTextSize(26);
        pages=new Pages(this);pages.feed=prefs.getBoolean("feed",true);
        root.addView(pages,new LinearLayout.LayoutParams(-1,0,1));
        empty=line(true);
        root.addView(empty,new LinearLayout.LayoutParams(-1,0,1));
        empty.addView(label("Лист PDF",32));
        TextView intro=label("Откройте книгу, чтобы начать чтение.\nМесто сохранится автоматически.",15);
        intro.setPadding(dp(16),dp(12),dp(16),dp(26));empty.addView(intro);
        button(empty,"Открыть PDF","Выбрать одну или несколько книг",180,this::choose);
        button(empty,"Библиотека","Папки и недавние книги",180,()->library.show());
        root.addView(foot,-1,-2);
        button(foot,"‹","Назад",48,()->pages.turn(-1)).setTextSize(30);
        number=button(foot,"","Перейти на страницу",0,this::jump);
        number.setSingleLine(false);number.setMaxLines(2);
        button(foot,"›","Вперёд",48,()->pages.turn(1)).setTextSize(30);
        mode=button(foot,"","Способ листания",110,this::layoutMode);
        root.setOnApplyWindowInsetsListener((v,in)->{
            v.setPadding(in.getSystemWindowInsetLeft(),in.getSystemWindowInsetTop(),
                in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom());return in;
        });
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        setContentView(root);
        paint();
        try{
            JSONArray list=new JSONArray(prefs.getString("tabs","[]"));
            for(int i=0;i<list.length();i++)tabs.add(Uri.parse(list.getString(i)));
        }catch(JSONException ignored){}
        library=new Library(this);
        Uri saved=Uri.parse(prefs.getString("active",""));
        if(state!=null||!external(getIntent()))select(tabs.contains(saved)?saved:tabs.isEmpty()?null:tabs.get(0));
    }
    void paint(){
        int[] c=colors[theme];
        root.setBackgroundColor(c[0]);pages.setBackgroundColor(c[2]);pages.setPaper(c[0],c[1],theme);
        for(LinearLayout row:new LinearLayout[]{top,foot,empty})
            for(int i=0;i<row.getChildCount();i++)((TextView)row.getChildAt(i)).setTextColor(c[1]);
        title.setTextColor(c[3]);mode.setTextColor(c[3]);
        GradientDrawable pill=new GradientDrawable();pill.setCornerRadius(dp(24));pill.setColor(c[3]);
        empty.getChildAt(2).setBackground(pill);((TextView)empty.getChildAt(2)).setTextColor(c[0]);
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.TRANSPARENT);
        View decor=getWindow().getDecorView();
        int mask=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility((decor.getSystemUiVisibility()&~mask)|(theme==3?0:mask));
    }
    AlertDialog.Builder dialog(String name){
        return new AlertDialog.Builder(this,theme==3?AlertDialog.THEME_DEVICE_DEFAULT_DARK:
            AlertDialog.THEME_DEVICE_DEFAULT_LIGHT).setTitle(name);
    }
    void palette(){
        AlertDialog.Builder menu=dialog("Оформление").setSingleChoiceItems(styles,theme,(d,i)->{
            theme=i;paint();save();d.dismiss();
        });
        if(pages.flow.enabled){
            LinearLayout settings=line(true),row=line(false);
            TextView size=label("Размер текста · "+pages.flow.size,16);
            size.setTextColor(colors[theme][1]);
            settings.setBackgroundColor(colors[theme][0]);
            settings.setPadding(dp(8),dp(16),dp(8),dp(6));settings.addView(size,-1,-2);
            SeekBar slider=new SeekBar(this);
            slider.setMax(Reflow.MAX-Reflow.MIN);slider.setProgress(pages.flow.size-Reflow.MIN);
            slider.setContentDescription("Размер текста");
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int i,boolean user){
                    pages.setFont(i+Reflow.MIN);size.setText("Размер текста · "+pages.flow.size);
                }
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
            button(row,"А−","Уменьшить текст",54,()->slider.incrementProgressBy(-1)).setTextColor(colors[theme][3]);
            row.addView(slider,new LinearLayout.LayoutParams(0,dp(48),1));
            button(row,"А+","Увеличить текст",54,()->slider.incrementProgressBy(1)).setTextColor(colors[theme][3]);
            settings.addView(row,-1,-2);
            menu.setView(settings).setPositiveButton("Готово",(d,i)->save());
        }else if(pages.count>0){
            menu.setNeutralButton("Крупный текст",(d,i)->{pages.setMode(2);save();palette();});
        }
        menu.show();
    }
    void layoutMode(){
        int selected=pages.flow.enabled?2:pages.feed?1:0;
        AlertDialog.Builder menu=dialog("Чтение").setSingleChoiceItems(
            new String[]{"Страницы · оригинал PDF","Лента · прокрутка","Текст · крупный шрифт"},selected,(d,i)->{
                pages.setMode(i);save();d.dismiss();
                if(i==2)Toast.makeText(this,"Размер шрифта — Аа или двумя пальцами",Toast.LENGTH_SHORT).show();
            }).setPositiveButton("Подсказки",(d,i)->tips());
        if(pages.flow.enabled)menu.setNeutralButton("Шрифт",(d,i)->palette());
        else menu.setNeutralButton("Сбросить масштаб",(d,i)->{pages.zoom=1;pages.move(0,0);});
        menu.show();
    }
    void tips(){
        dialog("Жесты").setMessage("Края — назад и вперёд. Центр — скрыть или вернуть панели. Два пальца меняют масштаб или шрифт.\n\nВ режиме «Текст» одна страница PDF занимает несколько экранов. Листайте касанием или свайпом. Точка на полях отмечает строку после смены размера. Если текста нет, появится оригинал.\n\nУдерживайте страницу для копирования. Нажмите на название книги для смены вкладки или на номер для перехода по PDF.")
            .setPositiveButton("Понятно",null).show();
    }
    void toggleBars(){
        if(active==null)return;
        hidden=!hidden;top.setVisibility(hidden?View.GONE:View.VISIBLE);foot.setVisibility(top.getVisibility());
        View decor=getWindow().getDecorView();
        int flags=View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        decor.setSystemUiVisibility(hidden?decor.getSystemUiVisibility()|flags:decor.getSystemUiVisibility()&~flags);
    }
    @Override public void onBackPressed(){if(hidden)toggleBars();else super.onBackPressed();}
    void jump(){
        if(pages.count==0)return;
        EditText input=new EditText(this);input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(pages.page+1));input.selectAll();input.setGravity(Gravity.CENTER);
        input.setTextColor(theme==3?Color.WHITE:Color.BLACK);
        AlertDialog d=dialog("Страница PDF 1 – "+pages.count).setView(input)
            .setPositiveButton("Перейти",null).setNegativeButton("Отмена",null).show();
        d.getButton(-1).setOnClickListener(v->{
            try{
                int p=Integer.parseInt(input.getText().toString());
                if(p>=1&&p<=pages.count){pages.go(p-1);d.dismiss();return;}
            }catch(NumberFormatException ignored){}
            input.setError("От 1 до "+pages.count);
        });
        input.setOnEditorActionListener((v,i,e)->{d.getButton(-1).performClick();return true;});
    }
    void choose(){
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(pick,1);
    }
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);external(i);}
    boolean external(Intent i){
        if(i==null||!Intent.ACTION_VIEW.equals(i.getAction())||i.getData()==null||
           !"content".equals(i.getData().getScheme()))return false;
        add(i.getData());select(i.getData());return true;
    }
    @Override protected void onActivityResult(int code,int result,Intent i){
        super.onActivityResult(code,result,i);
        if(code==Library.PICK){
            if(result==RESULT_OK&&i!=null)library.picked(i.getData());
            return;
        }
        if(code!=1||result!=RESULT_OK||i==null)return;
        Uri uri=i.getData();
        if(i.getClipData()!=null){
            for(int n=0;n<i.getClipData().getItemCount();n++){
                Uri u=i.getClipData().getItemAt(n).getUri();
                if(u!=null){add(u);if(uri==null)uri=u;}
            }
        }
        if(uri!=null){add(uri);select(uri);}
    }
    void add(Uri u){
        try{getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException ignored){}
        String name=u.getLastPathSegment();
        try(Cursor c=getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst())name=c.getString(0);
        }catch(Exception ignored){}
        addTab(u,name==null?"PDF":Catalog.title(name));
    }
    void addTab(Uri u,String name){
        Uri key=Catalog.key(u);
        if(!tabs.contains(u)){
            tabs.removeIf(t->Catalog.key(t).equals(key));
            tabs.add(u);
        }
        prefs.edit().putString("name"+u,name).apply();
    }
    String name(Uri u){return prefs.getString("name"+u,"PDF");}
    void select(Uri u){
        if(hidden)toggleBars();
        save();active=u;task++;index=null;
        boolean book=u!=null;
        updateTitle();
        pages.setVisibility(book?View.VISIBLE:View.GONE);foot.setVisibility(pages.getVisibility());
        empty.setVisibility(book?View.GONE:View.VISIBLE);chapters.setEnabled(book);
        Uri key=book?Catalog.key(u):null;
        pages.open(u,prefs.getInt("p"+key,0),prefs.getFloat("y"+key,0),prefs.getFloat("z"+key,1),prefs.getFloat("x"+key,0));
        changed();save();
    }
    void updateTitle(){
        String count=tabs.size()>1?" ("+tabs.size()+")":"";
        title.setText(active!=null?"▾  "+name(active)+count:"Лист PDF");
    }
    void books(){
        if(tabs.isEmpty()){choose();return;}
        ScrollView scroll=new ScrollView(this);LinearLayout list=line(true);scroll.addView(list);
        AlertDialog d=dialog("Вкладки").setView(scroll).setPositiveButton("Открыть PDF",(a,i)->choose()).create();
        for(Uri u:tabs){
            LinearLayout row=line(false);list.addView(row,-1,-2);
            TextView item=button(row,(u.equals(active)?"●  ":"")+name(u),name(u),0,()->{d.dismiss();select(u);});
            item.setTextColor(theme==3?Color.WHITE:Color.BLACK);item.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            item.setPadding(dp(20),0,0,0);
            TextView close=button(row,"×","Закрыть "+name(u),52,()->{
                d.dismiss();int i=tabs.indexOf(u);tabs.remove(u);
                library.releaseIfUnused(u);
                if(u.equals(active))select(tabs.isEmpty()?null:tabs.get(Math.min(i,tabs.size()-1)));
                else{updateTitle();save();}
            });close.setTextSize(23);close.setTextColor(item.getCurrentTextColor());
        }
        d.show();
    }
    void changed(){
        String progress=pages.count==0?"…":(pages.page+1)+" / "+pages.count;
        if(pages.flow.enabled&&pages.count>0)progress="PDF "+progress+"\n"+pages.flow.position();
        if(!progress.contentEquals(number.getText()))number.setText(progress);
        String style=pages.flow.enabled?"Текст  ▾":pages.feed?"Лента  ▾":"Страницы  ▾";
        if(!style.contentEquals(mode.getText()))mode.setText(style);
        main.removeCallbacks(saveLater);main.postDelayed(saveLater,600);
    }
    void save(){
        main.removeCallbacks(saveLater);
        JSONArray list=new JSONArray(); for(Uri u:tabs)list.put(u.toString());
        SharedPreferences.Editor ed=prefs.edit().putBoolean("feed",pages.feed).putInt("theme",theme)
            .putInt("fontSp",pages.flow.size)
            .putString("active",active==null?"":active.toString()).putString("tabs",list.toString());
        if(active!=null&&pages.count>0){
            Uri key=Catalog.key(active);
            ed.putBoolean("reflow"+key,pages.flow.enabled).putInt("char"+key,pages.flow.anchor);
            if(pages.flow.enabled&&pages.flow.screens()>0)
                ed.putFloat("screenFraction"+key,pages.flow.fraction());
            else if(!pages.flow.loading||prefs.getInt("p"+key,-1)!=pages.page)ed.remove("screenFraction"+key);
            ed.putInt("count"+key,pages.count).putInt("p"+key,pages.page).putFloat("y"+key,pages.offset)
                .putFloat("z"+key,pages.zoom).putFloat("x"+key,pages.x);
        }
        ed.apply();
    }
    void failed(String message){
        if(!isFinishing()&&!isDestroyed())dialog(message).setMessage("Если доступ к книге истёк, выберите её ещё раз. Место чтения сохранено.")
            .setPositiveButton("Выбрать PDF",(d,i)->choose()).setNegativeButton("Вкладки",(d,i)->books()).show();
    }
    void extract(int p){
        if(active==null||pages.count==0)return;
        if(p<0&&index!=null){contents();return;}
        final int job=++task;
        Uri uri=active;
        boolean share=pages.flow.enabled;
        AlertDialog wait=dialog(p<0?"Ищу главы…":"Читаю текст…")
            .setMessage(p<0?"Проверяю закладки, оглавление и заголовки книги.":"Обрабатываю страницу "+(p+1))
            .setNegativeButton("Отмена",(d,i)->task++).setOnCancelListener(d->task++).show();
        analysis.execute(()->{
            List<Entry> chapters=null;String text=null;
            try(PDDocument own=share?null:BookText.open(this,uri)){
                PDDocument doc=share?pages.flow.document(uri):own;
                if(p<0)chapters=BookText.chapters(doc,()->job!=task);
                else text=BookText.text(doc,p);
            }catch(Exception|LinkageError|OutOfMemoryError e){android.util.Log.w("ListPDF",e.getClass().getSimpleName());}
            final List<Entry> found=chapters;final String body=text;
            main.post(()->{
                if(isDestroyed()||isFinishing())return;
                wait.dismiss();
                if(job!=task)return;
                if(p<0&&found!=null){index=found;contents();}
                else if(body!=null&&!body.isEmpty()){
                    TextView t=label(body,18);t.setTextIsSelectable(true);t.setGravity(Gravity.START);
                    t.setTextColor(colors[theme][1]);t.setBackgroundColor(colors[theme][0]);
                    t.setPadding(dp(18),dp(14),dp(18),dp(14));t.setLineSpacing(0,1.25f);
                    ScrollView s=new ScrollView(this);s.addView(t);
                    dialog("Страница "+(p+1)).setView(s).setPositiveButton("Закрыть",null).show();
                }else Toast.makeText(this,body!=null?"На странице нет текстового слоя":"Не удалось извлечь текст PDF",Toast.LENGTH_LONG).show();
            });
        });
    }
    void contents(){
        if(index.isEmpty()){
            dialog("Главы не найдены").setMessage("В PDF нет доступного оглавления или распознаваемых заголовков. Для сканов нужен текстовый слой.")
                .setPositiveButton("К странице",(d,i)->jump()).setNegativeButton("Закрыть",null).show();return;
        }
        LinearLayout content=line(true);
        EditText filter=new EditText(this);filter.setHint("Найти главу или раздел");filter.setSingleLine();
        filter.setTextColor(colors[theme][1]);filter.setHintTextColor((colors[theme][1]&0xffffff)|0x99000000);
        content.setBackgroundColor(colors[theme][0]);content.addView(filter,-1,-2);
        ListView list=new ListView(this);
        ArrayAdapter<Entry> adapter=new ArrayAdapter<Entry>(this,android.R.layout.simple_list_item_1,new ArrayList<>(index)){
            @Override public View getView(int pos,View old,ViewGroup parent){
                TextView t=(TextView)super.getView(pos,old,parent);
                t.setTextSize(15);t.setTextColor(colors[theme][1]);
                t.setTypeface(getItem(pos).depth==0?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
                t.setPadding(dp(16),dp(10),dp(12),dp(10));return t;
            }
        };
        list.setAdapter(adapter);content.addView(list,-1,dp(410));
        AlertDialog d=dialog("Оглавление").setView(content).create();
        list.setOnItemClickListener((a,v,i,id)->{pages.go(adapter.getItem(i).page);d.dismiss();});
        filter.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){}
            public void afterTextChanged(Editable s){
                adapter.setNotifyOnChange(false);adapter.clear();String q=s.toString().toLowerCase(Locale.ROOT);
                for(Entry e:index)if(e.name.toLowerCase(Locale.ROOT).contains(q))adapter.add(e);
                adapter.notifyDataSetChanged();list.setSelection(0);
            }
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        d.show();
        int at=0;for(int i=0;i<index.size();i++)if(index.get(i).page<=pages.page)at=i;
        list.setSelection(at);
    }
    @Override protected void onStop(){library.stop();pages.trim();pages.flow.release();super.onStop();}
    @Override protected void onStart(){super.onStart();pages.invalidate();library.start();}
    @Override protected void onPause(){save();super.onPause();}
    @Override protected void onDestroy(){task++;library.destroy();pages.dispose();analysis.shutdown();main.removeCallbacksAndMessages(null);super.onDestroy();}
}
