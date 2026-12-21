package io.github.soslan5000.listpdf;

import java.util.*;
import java.util.regex.*;

/** Collects printed contents and estimates the PDF/printed page number difference. */
final class Chapters {
    static final class Entry {
        final String name;
        final int page,depth;
        Entry(String n,int p,int d){name=n; page=p; depth=d;}
        public String toString(){return (depth>0?"    ":"")+name+"   ·   "+(page+1);}
    }
    static Pattern regex(String text){return Pattern.compile("(?iu)^("+text+")\\b");}
    static final Pattern toc=regex("оглавление|содержание|contents|table of contents"),
        major=regex("(глава|часть|книга|урок|раздел|chapter|section|part|appendix|приложение)\\s*[\\p{L}\\d]+"),
        minor=regex("(тема|topic|§|параграф|совет|правило)\\s*\\d+|\\d+\\.\\d+"),
        named=regex("предисловие|введение|об авторах|послесловие|заключение|литература|библиография|предметный указатель|список литературы|приложения|introduction|preface|index|conclusion|references|bibliography"),
        target=Pattern.compile("^(.{2,160}?)[ .…·_]+(\\d{1,5})$"),
        margin=Pattern.compile("^(\\d{1,5})(?: |$)|(?:^| )(\\d{1,5})$");
    final List<Entry> rows=new ArrayList<>(), headings=new ArrayList<>();
    final Map<Integer,Integer> votes=new HashMap<>();
    final Set<String> seen=new HashSet<>();
    final int count;
    int last=-10;
    Chapters(int pages){count=pages;}
    static boolean structured(String s){return major.matcher(s).find()||minor.matcher(s).find();}
    void inspect(int p,List<String> lines){
        List<Entry> found=new ArrayList<>();
        String pending="", heading=null;
        int ordered=0,marked=0;
        boolean label=false;
        for(int i=0;i<lines.size();i++){
            String s=lines.get(i).trim().replaceAll("[\\s\\p{Zs}]+"," ");
            if(s.length()>200||s.isEmpty()) {pending="";continue;}
            if(i<4&&toc.matcher(s).find()){label=true;continue;}
            if(i<2||i>=lines.size()-2){
                Matcher m=margin.matcher(s);
                if(m.find()&&!structured(s)){
                    int v=Integer.parseInt(m.group(1)!=null?m.group(1):m.group(2));
                    int delta=p-v;
                    if(v>0&&v<=count&&Math.abs(delta)<100)
                        votes.put(delta,votes.getOrDefault(delta,0)+1);
                }
            }
            if(i<8&&s.length()<115&&heading==null&&(major.matcher(s).find()||named.matcher(s).matches())) heading=s;
            Matcher m=target.matcher(s);
            if(!m.matches()){
                pending=structured(s)?s:"";
                continue;
            }
            String title=m.group(1).trim();
            if(!pending.isEmpty()&&!structured(title))title=pending+" "+title;
            pending="";
            int page=Integer.parseInt(m.group(2));
            if(page<1||page>count||!title.matches(".*\\p{L}.*"))continue;
            title=title.replaceAll("(?iu)(?<=[а-яё])r","г").replaceAll("(?iu)^(глава|тема|раздел) s(?=\\.)","$1 5");
            if(structured(title))marked++;
            if(!found.isEmpty()&&page>=found.get(found.size()-1).page)ordered++;
            found.add(new Entry(title,page,minor.matcher(title).find()?1:0));
        }
        if((label||last+1==p||marked>=2)&&found.size()>=2&&ordered>=.7*(found.size()-1)){
            rows.addAll(found);last=p;
        }else if(label)last=p;
        else if(heading!=null&&seen.add(heading))headings.add(new Entry(heading,p,0));
    }
    List<Entry> result(){
        if(rows.isEmpty()){headings.sort(Comparator.comparingInt(a->a.page));return headings;}
        int best=1,shift=-1,marks=0;
        for(Map.Entry<Integer,Integer> v:votes.entrySet())
            if(v.getValue()>best){shift=v.getKey();best=v.getValue();}
        for(Entry e:rows)if(structured(e.name))marks++;
        rows.sort(Comparator.comparingInt(a->a.page));
        List<Entry> out=new ArrayList<>();
        Set<String> emitted=new HashSet<>();
        for(Entry e:rows){
            int page=e.page+shift;
            if(page<0||page>=count||!emitted.add(page+" "+e.name))continue;
            if(marks>=2&&!structured(e.name)&&!named.matcher(e.name).find())continue;
            out.add(new Entry(e.name,page,e.depth));
        }
        return out;
    }
}
