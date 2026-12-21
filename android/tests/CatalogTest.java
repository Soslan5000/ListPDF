package io.github.soslan5000.listpdf;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.widget.*;
import java.io.File;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE)
public class CatalogTest {
    final Uri root=DocumentsContract.buildTreeDocumentUri("test.files","primary:Books");
    final Uri child=DocumentsContract.buildTreeDocumentUri("test.files","sub");
    final Uri file=DocumentsContract.buildDocumentUriUsingTree(root,"one");
    final Uri plain=DocumentsContract.buildDocumentUri("test.files","one");
    File db;
    ContentResolver resolver;
    int copies;
    boolean inaccessible;

    @Before public void setup(){
        Context ctx=RuntimeEnvironment.getApplication();
        db=new File(ctx.getCacheDir(),"books.db");
        resolver=ctx.getContentResolver();
        ShadowContentResolver.registerProviderInternal("test.files",new ContentProvider(){
            public boolean onCreate(){return true;}
            public Cursor query(Uri u,String[] projection,String selection,String[] args,String order){
                assertEquals("children",u.getLastPathSegment());
                if(inaccessible)throw new SecurityException("grant revoked");
                MatrixCursor rows=new MatrixCursor(projection);
                if("sub".equals(DocumentsContract.getDocumentId(u))){
                    rows.addRow(new Object[]{"two","Второй","application/pdf"});
                    rows.addRow(new Object[]{"bad","не книга.txt","text/plain"});
                    rows.addRow(new Object[]{"sub","Cycle",Document.MIME_TYPE_DIR});
                }else{
                    rows.addRow(new Object[]{"one","Трёхтомник_100%.PDF","application/octet-stream"});
                    rows.addRow(new Object[]{"sub","More",Document.MIME_TYPE_DIR});
                    for(int n=0;n<copies;n++)rows.addRow(new Object[]{"b"+n,"Book "+n+".pdf","application/pdf"});
                }
                return rows;
            }
            public String getType(Uri u){throw new AssertionError();}
            public Uri insert(Uri u,ContentValues v){throw new AssertionError();}
            public int update(Uri u,ContentValues v,String w,String[] a){throw new AssertionError();}
            public int delete(Uri u,String w,String[] a){throw new AssertionError();}
        });
    }
    int count(String query){
        try(Cursor c=Catalog.search(db,query)){return c.getCount();}
    }
    int refresh(){
        return Catalog.refresh(db,resolver,Arrays.asList(root.toString(),child.toString()),new CancellationSignal());
    }
    @Test public void recursiveScanSearchAndRefresh(){
        assertEquals(0,refresh());
        assertEquals(2,count(""));
        assertEquals(1,count("ТРЕХтомник"));
        assertEquals(1,count("_100%"));
        assertEquals(1,count("втор"));
        assertEquals(0,count("не книга"));
        assertEquals(plain,Catalog.key(file));
        assertTrue(Catalog.inside(file,root));
        assertFalse(Catalog.inside(plain,root));
        assertEquals(plain,Catalog.key(plain));
        assertEquals("50%",Library.progress(50,100));
        assertEquals("100%",Library.progress(99,100));
        assertEquals("",Library.progress(0,0));
        copies=10000;
        assertEquals(0,refresh());
        assertEquals(10002,count(""));
        assertEquals(1,count("Book 9999"));
        copies=0;
        assertEquals(0,refresh());
        assertEquals(2,count(""));
        CancellationSignal stop=new CancellationSignal();stop.cancel();
        try{Catalog.refresh(db,resolver,Collections.singleton(root.toString()),stop);fail();}
        catch(OperationCanceledException expected){}
        assertEquals(2,count(""));
        inaccessible=true;
        assertEquals(2,refresh());
        assertEquals(0,count(""));
    }
    @Test public void readingPositionRecentAndRemoval()throws Exception{
        ActivityController<Reader> controller=Robolectric.buildActivity(Reader.class).setup();
        Reader r=controller.get();
        Library library=r.library;
        for(int i=0;i<50;i++)library.remember(Uri.parse("content://test.files/document/id"+i));
        assertEquals(Library.LIMIT,library.history.size());
        r.addTab(file,"Трёхтомник");
        library.remember(file);
        r.active=file;r.pages.page=19;r.pages.count=60;r.save();
        assertEquals(19,r.prefs.getInt("p"+plain,-1));
        assertEquals(60,r.prefs.getInt("count"+plain,-1));
        assertEquals(file,library.history.get(0));
        library.folders.add(root.toString());library.saveFolders();
        library.show();
        library.refresh();
        r.analysis.submit(()->{}).get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        r.analysis.submit(()->{}).get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        ListView list=ShadowAlertDialog.getLatestAlertDialog().findViewById(android.R.id.list);
        if(list==null){
            android.view.View view=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            list=findList(view);
        }
        assertNotNull(list);
        assertEquals(2,list.getCount());
        assertEquals("Трёхтомник_100%",((Cursor)list.getItemAtPosition(1)).getString(2));
        android.view.View row=list.getAdapter().getView(1,null,list);
        TextView[] text=(TextView[])row.getTag();
        assertEquals("31%",text[2].getText().toString());
        assertSame(row,list.getAdapter().getView(0,row,list));
        assertEquals("",text[2].getText().toString());
        library.remember(plain);
        library.remember(file);
        assertFalse(library.history.contains(plain));
        assertEquals(1,Collections.frequency(library.history,file));
        library.remove(root);
        assertTrue(r.tabs.isEmpty());
        assertFalse(library.history.contains(file));
        assertEquals(19,r.prefs.getInt("p"+plain,-1));
        controller.pause().stop().destroy();
    }
    @Test public void folderAndHistorySurviveRestart()throws Exception{
        ActivityController<Reader> first=Robolectric.buildActivity(Reader.class).setup();
        Reader before=first.get();
        before.library.folders.add(root.toString());
        before.library.saveFolders();
        before.library.remember(file);
        first.pause().stop().destroy();
        copies=7;
        ActivityController<Reader> second=Robolectric.buildActivity(Reader.class).setup();
        Reader after=second.get();
        after.analysis.submit(()->{}).get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(9,count(""));
        assertEquals(file,after.library.history.get(0));
        second.pause().stop().destroy();
    }
    ListView findList(android.view.View v){
        if(v instanceof ListView)return (ListView)v;
        if(v instanceof android.view.ViewGroup){
            android.view.ViewGroup g=(android.view.ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){
                ListView result=findList(g.getChildAt(i));
                if(result!=null)return result;
            }
        }
        return null;
    }
}
