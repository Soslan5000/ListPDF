package io.github.soslan5000.listpdf;

import android.net.Uri;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ReflowTest {
    private ActivityController<Reader> activity;
    private Reader host;
    private Pages pages;
    private Reflow flow;
    @Before public void start(){
        activity=Robolectric.buildActivity(Reader.class).setup();
        host=activity.get();pages=host.pages;flow=pages.flow;
        host.active=Uri.parse("content://test.files/document/book");
        host.tabs.add(host.active);
        pages.layout(0,0,390,600);
        pages.count=30;pages.page=12;flow.enabled=true;
    }
    @After public void stop(){activity.pause().stop().destroy();}

    FlowText sample(){
        FlowText.Builder b=new FlowText.Builder();
        for(int i=0;i<48;i++)b.add("Параграф "+i+". Это пример для проверки размера текста и разбиения на строки.",
            .10f,.86f,.04f+.019f*i,.008f);
        return b.finish();
    }

    @Test public void pageLocalOffsetsAndHyphens(){
        FlowText.Builder b=new FlowText.Builder();
        b.add("14",.05f,.08f,.03f,.02f);
        b.add("Сло-",.1f,.9f,.2f,.02f);
        b.add("во и ещё одна строка.",.1f,.9f,.23f,.02f);
        b.add("Новый абзац.",.13f,.73f,.33f,.02f);
        FlowText t=b.finish();
        assertEquals("Слово и ещё одна строка.\nНовый абзац.",t.text);
        int paragraph=t.text.indexOf("Новый");
        assertEquals(paragraph,t.atHeight(.32f));
        assertEquals(.31f,t.heightAt(paragraph),.001f);
        FlowText.Builder ocr=new FlowText.Builder();
        for(int i=0;i<6;i++)ocr.add("строка",.1f,.9f,.1f+.03f*i,.009f);
        ocr.add("Абзац",.1f,.9f,.32f,.01f);
        assertEquals("строка строка строка строка строка строка\nАбзац",ocr.finish().text);
        assertArrayEquals(new int[]{0,2,3,4},Reflow.breaks(new int[]{0,10,21,44,64},22));
        assertArrayEquals(new int[]{0,1,2},Reflow.breaks(new int[]{0,30,60},2));
        assertEquals("25%",Library.progress(0,1,.25f));
        assertEquals("100%",Library.progress(0,1,1));
    }

    @Test public void forwardBackwardNoMissingCharacters(){
        FlowText t=sample();flow.display(t);
        assertTrue(flow.screens()>1);
        int total=flow.screens(),end=0;
        for(int i=0;i<total;i++){
            assertEquals(i,flow.screen);
            assertEquals(end,flow.from());
            assertTrue(flow.to()>end);
            end=flow.to();
            if(i<total-1)pages.turn(1);
            assertEquals(12,pages.page);
        }
        assertEquals(t.text.length(),end);
        assertFalse(flow.turn(1));
        while(flow.screen>0){
            int previous=flow.from();pages.turn(-1);
            assertEquals(previous,flow.to());
        }
        assertFalse(flow.turn(-1));
        flow.cancel();flow.anchor=Reflow.LAST;flow.display(t);
        assertEquals(total-1,flow.screen);
        assertEquals(flow.from(),flow.anchor);
    }

    @Test public void resizeRotateSwitchAndRestore(){
        FlowText t=sample();
        flow.display(t);pages.setFont(16);
        int small=flow.screens();
        flow.turn(1);int position=flow.anchor;
        assertTrue(position>0);
        pages.setFont(30);
        assertTrue(flow.screens()>small);
        assertTrue(flow.from()<=position&&flow.to()>position);
        pages.layout(0,0,740,330);
        assertTrue(flow.from()<=position&&flow.to()>position);
        assertEquals(position,flow.anchor);
        host.save();
        assertEquals(position,host.prefs.getInt("char"+host.active,-1));
        assertTrue(host.prefs.getBoolean("reflow"+host.active,false));
        assertEquals(30,host.prefs.getInt("fontSp",0));
        assertEquals(12,host.prefs.getInt("p"+host.active,-1));
        pages.setMode(0);assertEquals(12,pages.page);
        assertEquals(position,flow.anchor);
        flow.reset(true,host.prefs.getInt("char"+host.active,-1));flow.display(t);
        assertTrue(flow.from()<=position&&flow.to()>position);
        pages.go(19);
        assertEquals(19,pages.page);assertEquals(0,flow.anchor);
        flow.cancel();flow.display(null);
        assertTrue(flow.fallback);assertFalse(flow.turn(-1));
    }
}
