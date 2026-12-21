package io.github.soslan5000.listpdf;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.CursorWrapper;
import android.database.sqlite.*;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.File;
import java.util.*;

/** A disposable index of metadata. No document streams, thumbnails or PDF decoders. */
final class Catalog {
    static final String[] COLUMNS={"_id","uri","title","folder"};
    private static final String[] FIELDS={
        Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE
    };
    private static final class Directory {
        final String id, path;
        Directory(String id,String path){this.id=id;this.path=path;}
    }
    static String fold(String s){return s.toLowerCase(Locale.ROOT).replace('ё','е');}
    static String title(String name){
        return name.length()>4&&name.regionMatches(true,name.length()-4,".pdf",0,4)?
            name.substring(0,name.length()-4):name;
    }
    // A document picked directly and the same file reached via a folder share a position.
    static Uri key(Uri uri){
        try{
            String id=DocumentsContract.getDocumentId(uri);
            return DocumentsContract.buildDocumentUri(uri.getAuthority(),id);
        }catch(IllegalArgumentException|UnsupportedOperationException e){return uri;}
    }
    static String folderName(Uri tree){
        String id=DocumentsContract.getTreeDocumentId(tree);
        String name=id.substring(Math.max(id.lastIndexOf('/'),id.lastIndexOf(':'))+1);
        return name.isEmpty()?id:name;
    }
    static boolean inside(Uri u,Uri tree){
        return DocumentsContract.isTreeUri(u)&&tree.getAuthority().equals(u.getAuthority())&&
            DocumentsContract.getTreeDocumentId(tree).equals(DocumentsContract.getTreeDocumentId(u));
    }

    // Keep one provider cursor open. SQLite enforces deduplication for overlapping folders.
    static int refresh(File file,ContentResolver resolver,Collection<String> roots,CancellationSignal stop){
        int errors=0;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,null)){
            db.execSQL("CREATE TABLE IF NOT EXISTS books (_id INTEGER PRIMARY KEY, doc TEXT UNIQUE, "+
                "uri TEXT, title TEXT, folder TEXT, folded TEXT)");
            db.beginTransaction();
            try(SQLiteStatement put=db.compileStatement(
                    "INSERT OR IGNORE INTO books(doc,uri,title,folder,folded) VALUES(?,?,?,?,?)")){
                db.delete("books",null,null);
                for(String root:roots){
                    stop.throwIfCanceled();
                    Uri tree=Uri.parse(root);
                    Set<String> visited=new HashSet<>();
                    ArrayDeque<Directory> todo=new ArrayDeque<>();
                    todo.add(new Directory(DocumentsContract.getTreeDocumentId(tree),folderName(tree)));
                    while(!todo.isEmpty()){
                        stop.throwIfCanceled();
                        Directory dir=todo.removeLast();
                        if(!visited.add(dir.id))continue;
                        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,dir.id);
                        try(Cursor c=resolver.query(children,FIELDS,null,null,null,stop)){
                            if(c==null){errors++;continue;}
                            while(c.moveToNext()){
                                stop.throwIfCanceled();
                                String id=c.getString(0),name=c.getString(1),type=c.getString(2);
                                if(id==null||name==null)continue;
                                if(Document.MIME_TYPE_DIR.equals(type)){
                                    todo.add(new Directory(id,dir.path+" / "+name));
                                }else if("application/pdf".equalsIgnoreCase(type)||fold(name).endsWith(".pdf")){
                                    Uri u=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                                    String text=title(name);
                                    put.bindString(1,key(u).toString());
                                    put.bindString(2,u.toString());
                                    put.bindString(3,text);
                                    put.bindString(4,dir.path);
                                    put.bindString(5,fold(text));
                                    put.executeInsert();
                                }
                            }
                            if(c.getExtras().getBoolean(DocumentsContract.EXTRA_LOADING,false))errors++;
                        }catch(OperationCanceledException e){throw e;}
                        catch(SQLiteException e){throw e;}
                        catch(RuntimeException unavailable){errors++;}
                    }
                }
                stop.throwIfCanceled();
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        return errors;
    }

    static Cursor search(File file,String query){
        SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READONLY);
        try{
            Cursor result=db.query("books",COLUMNS,"instr(folded,?)>0",
                new String[]{fold(query.trim())},null,null,"folded, folder");
            result.getCount(); // Populate the first cursor window on the worker.
            return new CursorWrapper(result){
                @Override public void close(){if(!isClosed()){super.close();db.close();}}
            };
        }catch(RuntimeException e){db.close();throw e;}
    }
}
