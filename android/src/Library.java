package io.github.soslan5000.listpdf;

import android.app.AlertDialog;
import android.content.*;
import android.database.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;

import java.io.File;
import java.util.*;

final class Library {
    static final int PICK=2, LIMIT=32;
    final Reader host;
    final File file;
    final SharedPreferences prefs;
    final List<Uri> history=new ArrayList<>();
    final Set<String> folders;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable search=this::load;
    private CancellationSignal scan;
    private boolean refreshNeeded, recent;
    private long lastRefresh;
    private int request, errors;
    private AlertDialog sheet;
    private EditText filter;
    private TextView status, allButton, recentButton;
    private CursorAdapter adapter;
    private ListView list;

    Library(Reader reader){
        host=reader;
        prefs=host.prefs;
        file=new File(host.getCacheDir(),"books.db");
        folders=new TreeSet<>(prefs.getStringSet("folders",Collections.emptySet()));
        try{
            JSONArray stored=new JSONArray(prefs.getString("recent","[]"));
            for(int i=0;i<stored.length()&&i<LIMIT;i++)history.add(Uri.parse(stored.getString(i)));
        }catch(JSONException ignored){}
        for(Uri u:host.tabs)if(history.size()<LIMIT&&!history.contains(u))history.add(u);
        refreshNeeded=!folders.isEmpty();
    }
    void start(){
        if(refreshNeeded||(!folders.isEmpty()&&scan==null&&SystemClock.elapsedRealtime()-lastRefresh>60000))refresh();
    }
    void stop(){
        if(scan!=null){scan.cancel();scan=null;refreshNeeded=true;}
    }
    void destroy(){
        stop();if(sheet!=null)sheet.dismiss();ui.removeCallbacksAndMessages(null);
    }
    void remember(Uri uri){
        Uri key=Catalog.key(uri);
        if(!history.isEmpty()&&uri.equals(history.get(0)))return;
        for(int i=history.size()-1;i>=0;i--){
            Uri old=history.get(i);
            if(Catalog.key(old).equals(key)){
                history.remove(i);
                if(!old.equals(uri))releaseIfUnused(old);
            }
        }
        history.add(0,uri);
        if(history.size()>LIMIT)releaseIfUnused(history.remove(LIMIT));
        saveHistory();
    }
    void saveHistory(){
        JSONArray a=new JSONArray();
        for(Uri u:history)a.put(u.toString());
        prefs.edit().putString("recent",a.toString()).apply();
    }
    void releaseIfUnused(Uri uri){
        if(history.contains(uri)||host.tabs.contains(uri))return;
        for(String f:folders)if(Catalog.inside(uri,Uri.parse(f)))return;
        try{host.getContentResolver().releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException ignored){}
    }
    void refresh(){
        stop();
        refreshNeeded=false;
        request++;
        errors=0;
        if(folders.isEmpty()){
            if(sheet!=null)load();
            host.analysis.execute(()->android.database.sqlite.SQLiteDatabase.deleteDatabase(file));
            return;
        }
        List<String> roots=new ArrayList<>(folders);
        CancellationSignal signal=new CancellationSignal();
        scan=signal;
        if(sheet!=null){if(!recent)adapter.changeCursor(null);message();}
        host.analysis.execute(()->{
            int skipped;
            try{skipped=Catalog.refresh(file,host.getContentResolver(),roots,signal);}
            catch(OperationCanceledException cancelled){return;}
            catch(RuntimeException failure){skipped=-1;}
            final int result=skipped;
            ui.post(()->{
                if(scan!=signal||host.isDestroyed())return;
                lastRefresh=SystemClock.elapsedRealtime();
                scan=null;errors=result;
                if(sheet!=null)load();
            });
        });
    }

    void pick(){
        Intent choose=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{host.startActivityForResult(choose,PICK);}
        catch(ActivityNotFoundException e){toast("На устройстве нет приложения для выбора папки");}
    }
    void picked(Uri tree){
        if(tree==null||!android.provider.DocumentsContract.isTreeUri(tree))return;
        try{host.getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException e){toast("Не удалось сохранить доступ. Выберите другую папку.");return;}
        folders.add(tree.toString());saveFolders();
        if(sheet==null)show();
        filter.setText("");recent=false;refresh();load();
    }
    void toast(String s){Toast.makeText(host,s,Toast.LENGTH_LONG).show();}
    void saveFolders(){prefs.edit().putStringSet("folders",new TreeSet<>(folders)).apply();}
    void manage(){
        if(folders.isEmpty()){pick();return;}
        String[] roots=folders.toArray(new String[0]);
        String[] names=new String[roots.length];
        for(int i=0;i<roots.length;i++){
            Uri tree=Uri.parse(roots[i]);
            names[i]=android.provider.DocumentsContract.getTreeDocumentId(tree);
        }
        host.dialog("Папки библиотеки").setItems(names,(d,i)->{
            Uri tree=Uri.parse(roots[i]);
            host.dialog(Catalog.folderName(tree)).setMessage("Убрать папку из библиотеки и закрыть её вкладки? Файлы останутся на месте.")
                .setNegativeButton("Отмена",null).setPositiveButton("Убрать",(a,b)->remove(tree)).show();
        }).setPositiveButton("Добавить папку",(d,i)->pick()).setNegativeButton("Закрыть",null).show();
    }
    void remove(Uri tree){
        folders.remove(tree.toString());saveFolders();
        host.tabs.removeIf(u->Catalog.inside(u,tree));
        history.removeIf(u->Catalog.inside(u,tree));saveHistory();
        if(host.active!=null&&Catalog.inside(host.active,tree))host.select(host.tabs.isEmpty()?null:host.tabs.get(0));
        else{host.updateTitle();host.save();}
        try{host.getContentResolver().releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException ignored){}
        refresh();
    }
    void show(){
        if(sheet!=null)return;
        host.save();
        recent=folders.isEmpty()&&!history.isEmpty();
        int[] c=Reader.colors[host.theme];
        LinearLayout body=host.line(true),head=host.line(false),modes=host.line(false);
        body.setBackgroundColor(c[0]);
        TextView caption=host.label("Библиотека",19);
        caption.setTypeface(Typeface.DEFAULT_BOLD);caption.setTextColor(c[1]);caption.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        caption.setPadding(host.dp(14),0,0,0);
        head.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
        host.button(head,"Папки","Управление папками",68,this::manage).setTextColor(c[3]);
        TextView reload=host.button(head,"↻","Обновить",48,()->{
            if(folders.isEmpty())pick();
            else if(scan==null){recent=false;refresh();load();}
        });
        reload.setTextColor(c[3]);reload.setTextSize(23);
        body.addView(head,-1,-2);
        filter=new EditText(host);filter.setSingleLine();filter.setHint("Поиск по названию");
        filter.setTextSize(16);filter.setTextColor(c[1]);filter.setHintTextColor((c[1]&0xffffff)|0x99000000);
        filter.setPadding(host.dp(14),host.dp(10),host.dp(14),host.dp(12));body.addView(filter,-1,-2);
        allButton=host.button(modes,"В папках","Все найденные PDF",0,()->{recent=false;load();});
        recentButton=host.button(modes,"Недавние","Недавно открытые книги",0,()->{recent=true;load();});
        body.addView(modes,-1,-2);
        status=host.label("",14);status.setTextColor(c[1]);status.setPadding(host.dp(14),host.dp(5),host.dp(14),host.dp(7));
        body.addView(status,-1,-2);
        list=new ListView(host);
        list.setDividerHeight(1);
        adapter=new CursorAdapter(host,null,0){
            public View newView(Context context,Cursor cursor,ViewGroup parent){
                LinearLayout row=host.line(false),names=host.line(true);
                row.setPadding(host.dp(12),host.dp(10),host.dp(10),host.dp(10));
                TextView title=host.label("",16),subtitle=host.label("",12),progress=host.label("",14);
                title.setTextColor(c[1]);subtitle.setTextColor(c[1]);subtitle.setAlpha(.72f);
                title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);title.setGravity(Gravity.START);
                subtitle.setSingleLine();subtitle.setEllipsize(TextUtils.TruncateAt.START);subtitle.setGravity(Gravity.START);
                progress.setTextColor(c[3]);progress.setTypeface(Typeface.DEFAULT_BOLD);
                names.addView(title,-1,-2);names.addView(subtitle,-1,-2);
                row.addView(names,new LinearLayout.LayoutParams(0,-2,1));row.addView(progress);
                row.setTag(new TextView[]{title,subtitle,progress});
                return row;
            }
            public void bindView(View row,Context context,Cursor cursor){
                TextView[] views=(TextView[])row.getTag();
                Uri key=Catalog.key(Uri.parse(cursor.getString(1)));
                int pages=prefs.getInt("count"+key,0),n=prefs.getInt("p"+key,0);
                views[0].setText(cursor.getString(2));
                String detail=cursor.getString(3);
                if(recent)detail=pages>0?"Стр. "+(n+1)+" из "+pages:"PDF";
                views[1].setText(detail);
                views[2].setText(progress(n,pages,prefs.getFloat("screenFraction"+key,-1)));
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((v,w,pos,id)->{
            Cursor cur=(Cursor)adapter.getItem(pos);
            if(cur==null)return;
            Uri uri=Uri.parse(cur.getString(1));String name=cur.getString(2);
            sheet.dismiss();
            host.addTab(uri,name);
            host.select(uri);
        });
        body.addView(list,new LinearLayout.LayoutParams(-1,host.dp(360),1));
        filter.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int d){}
            public void onTextChanged(CharSequence s,int a,int b,int d){}
            public void afterTextChanged(Editable s){request++;ui.removeCallbacks(search);ui.postDelayed(search,160);}
        });
        sheet=host.dialog(null).setView(body).setNegativeButton("Закрыть",null)
            .setPositiveButton("Открыть PDF",(d,i)->host.choose()).create();
        sheet.setOnDismissListener(d->{
            request++;ui.removeCallbacks(search);adapter.changeCursor(null);adapter=null;
            list=null;filter=null;status=allButton=recentButton=null;sheet=null;
        });
        sheet.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN|
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.show();load();
    }
    static String progress(int index,int pages){
        return progress(index,pages,-1);
    }
    static String progress(int index,int pages,float fraction){
        if(pages<=0)return "";
        boolean end=index>=pages-1&&(fraction<0||fraction>=1);
        int percent=end?100:Math.min(99,(int)(100.0*(Math.max(0,index)+Math.max(0,fraction))/pages));
        return percent+"%";
    }
    private void style(TextView button,boolean active){
        int[] c=Reader.colors[host.theme];
        button.setTextColor(active?c[0]:c[1]);button.setBackgroundColor(active?c[3]:c[0]);
        button.setSelected(active);
    }
    void message(){
        String info="";
        if(!recent&&folders.isEmpty())info="Нажмите «Папки» и выберите папку с книгами. Подпапки добавятся автоматически.";
        else if(!recent&&scan!=null)info="Ищу PDF…";
        else if(!recent&&errors!=0)info="Не все папки доступны. Проверьте доступ в разделе «Папки».";
        else if(adapter.getCount()==0)info=filter.length()>0?"Ничего не найдено":recent?"Вы ещё не открывали книги":"В папках нет PDF";
        status.setText(info);status.setVisibility(info.isEmpty()?View.GONE:View.VISIBLE);
    }
    void load(){
        ui.removeCallbacks(search);
        if(sheet==null)return;
        int id=++request;
        style(recentButton,recent);style(allButton,!recent);
        String query=Catalog.fold(filter.getText().toString().trim());
        if(recent){
            MatrixCursor c=new MatrixCursor(Catalog.COLUMNS,history.size());
            for(Uri u:history){
                String name=host.name(u);
                if(Catalog.fold(name).contains(query))c.addRow(new Object[]{c.getCount(),u.toString(),name,""});
            }
            adapter.changeCursor(c);list.setSelection(0);message();return;
        }
        adapter.changeCursor(null);
        if(scan!=null||folders.isEmpty()||errors<0){message();return;}
        status.setVisibility(View.GONE);
        host.analysis.execute(()->{
            Cursor rows=null;
            try{rows=Catalog.search(file,query);}catch(RuntimeException ignored){}
            final Cursor result=rows;
            ui.post(()->{
                if(id!=request||sheet==null){if(result!=null)result.close();return;}
                if(result==null)errors=-1;
                adapter.changeCursor(result);list.setSelection(0);message();
            });
        });
    }
}
