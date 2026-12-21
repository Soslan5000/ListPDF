package io.github.soslan5000.listpdf;

import java.util.ArrayList;
import java.util.Arrays;

/** Normalized text of ONE PDF page, with source coordinates for mode changes. */
final class FlowText {
    private static final class Line {
        final String value;
        final float left,right,y,height;
        Line(String s,float x,float end,float top,float h){
            value=s;left=x;right=end;y=top;height=h;
        }
    }
    static final class Builder {
        private final ArrayList<Line> lines=new ArrayList<>();
        private float left=Float.MAX_VALUE,right;
        void add(String text,float x,float end,float top,float height){
            String s=text.replace('\u00a0',' ').replace('\u00ad','\u2010').trim();
            if(s.isEmpty())return;
            lines.add(new Line(s,x,end,top,Math.max(.001f,height)));
            left=Math.min(left,x);right=Math.max(right,end);
        }
        // OCR font metrics can be much shorter than the actual line spacing.
        private float typicalGap(){
            if(lines.size()<6)return 0;
            float[] gaps=new float[lines.size()-1];
            for(int i=0;i<gaps.length;i++)gaps[i]=lines.get(i+1).y-lines.get(i).y;
            Arrays.sort(gaps);
            return gaps[gaps.length/2];
        }
        FlowText finish(){
            StringBuilder out=new StringBuilder();
            int[] starts=new int[lines.size()];
            float[] ys=new float[lines.size()];
            float gap=typicalGap();
            Line prev=null;
            int used=0;
            for(Line row:lines){
                if(lines.size()>2&&(row.y<.08f||row.y>.92f)&&row.value.matches("[0-9]{1,5}"))continue;
                if(prev!=null){
                    float h=Math.max(row.height,prev.height);
                    int n=out.length();
                    char last=out.charAt(n-1);
                    boolean join=(last=='-'||last=='\u2010')&&n>1&&Character.isLetter(out.charAt(n-2))
                        &&Character.isLowerCase(row.value.charAt(0));
                    boolean paragraph=row.y-prev.y>Math.max(gap*1.35f,h*2.2f)||prev.right-left<.73f*(right-left)
                        ||(row.left-left>.035f&&prev.left-left<.025f)
                        ||row.value.startsWith("• ")||row.value.startsWith("— ")
                        ||row.value.matches("[0-9]{1,3}[.)]\\s.*");
                    if(join){
                        if(!row.value.matches("(?iu)(то|либо|нибудь|таки|ка|из|за|под)\\b.*"))out.setLength(n-1);
                    }else out.append(paragraph?'\n':' ');
                }
                starts[used]=out.length();
                ys[used++]=Math.max(0,Math.min(.999f,row.y-row.height));
                out.append(row.value);
                prev=row;
            }
            return new FlowText(out.toString(),Arrays.copyOf(starts,used),Arrays.copyOf(ys,used));
        }
    }

    final String text;
    private final int[] starts;
    private final float[] heights;
    private FlowText(String text,int[] starts,float[] heights){
        this.text=text;this.starts=starts;this.heights=heights;
    }
    int atHeight(float y){
        int best=0;
        for(int i=1;i<starts.length;i++)if(heights[i]<=y)best=starts[i];
        return best;
    }
    float heightAt(int character){
        if(character<=0||starts.length==0)return 0;
        int i=Arrays.binarySearch(starts,character);
        return heights[i>=0?i:Math.max(0,-i-2)];
    }
}
