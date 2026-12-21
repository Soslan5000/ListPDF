using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Linq;
using System.Windows.Forms;

sealed partial class Reader
{
    readonly Font[] fonts=new Font[6];
    readonly ToolTip tips=new ToolTip { InitialDelay=430, ReshowDelay=100 };
    readonly TextBox input=new TextBox { Visible=false,BorderStyle=BorderStyle.None,
        MaxLength=8,TextAlign=HorizontalAlignment.Center };
    bool draggingFile;
    Point mouse=new Point(-1,-1);
    Color C(int c) { return Color.FromArgb(c>>16,(c>>8)&255,c&255); }
    bool Dark { get { return mode==Paper.Night; } }
    bool Warm { get { return mode==Paper.Parchment; } }
    Color Ink { get { return C(Dark?0xEAE4D8:Warm?0x382D22:0x243530); } }
    Color Muted { get { return C(Dark?0xb0b9b8:Warm?0x726452:0x54675f); } }
    Color Bar { get { return C(Dark?0x262e31:Warm?0xfff9eb:0xfcfcf9); } }
    Color Border { get { return C(Dark?0x434c50:Warm?0xd9cbb1:0xd5ded9); } }
    Color Accent { get { return C(Dark?0x9cd4bf:0x23604f); } }
    Color Hover { get { return C(Dark?0x394649:Warm?0xeee3cc:0xe3eee9); } }
    Color Ground { get { return C(Dark?0x12171a:Warm?0xd5c6a9:0xdde3e0); } }
    static readonly int[] sheets={0xffffff,0xf4f3e5,0xf2debb,0x1e2327};
    static readonly string[] names={"Оригинал","Бумага","Пергамент","Ночь"};

    void SetupUI()
    {
        fonts[0]=new Font("Segoe UI",10);
        fonts[1]=new Font("Segoe UI Semibold",10);
        fonts[2]=new Font("Segoe MDL2 Assets",12);
        fonts[3]=new Font("Georgia",22);
        fonts[4]=new Font("Segoe UI",11);
        fonts[5]=new Font("Segoe MDL2 Assets",8);
        input.Font=fonts[1];
        input.LostFocus+=(s,e)=>input.Hide();
        Controls.Add(input);
    }

    class Hit {
        public Rectangle Box;
        public string Text, Tip;
        public Action Click;
        public int Font, Theme=-1;
        public bool Active, Primary;
        public Tab Tab;
    }
    readonly List<Hit> buttons=new List<Hit>();
    Hit Add(int x,int y,int w,int h,string label,string tip,Action run,int font=2)
    {
        var hit=new Hit { Box=new Rectangle(x,y,w,h), Text=label,Tip=tip,Click=run,Font=font };
        buttons.Add(hit); return hit;
    }
    int firstTab;
    Rectangle thumb, numberBox;
    int CenterY { get { return H/2-U(18); } }
    void BuildButtons()
    {
        buttons.Clear();
        thumb=Rectangle.Empty;
        contentsButton=Rectangle.Empty;
        input.Hide();
        if (full) return;
        if (active==null) {
            Add((W-U(190))/2,CenterY+U(53),U(190),U(46),"Открыть PDF","Открыть PDF  ·  Ctrl+O",Choose,1).Primary=true;
            int[] widths={122,106,134,90};
            int left=(W-U(widths.Sum()+18))/2;
            for (int i=0;i<4;i++) {
                Paper m=(Paper)i;
                Add(left,H-U(68),U(widths[i]),U(36),names[i],names[i],()=>SetPaper(m),0).Theme=i;
                left+=U(widths[i]+6);
            }
            return;
        }
        int count=Math.Min(tabs.Count,Math.Max(1,(W-U(132))/U(145)));
        bool overflow=tabs.Count>count;
        firstTab=Math.Max(0,Math.Min(firstTab,tabs.Count-count));
        if (Index<firstTab) firstTab=Index;
        if (Index>=firstTab+count) firstTab=Index-count+1;
        int x=U(9), tw=Math.Min(U(234),(W-U(60)-(overflow?U(70):0))/count);
        for (int i=firstTab;i<firstTab+count;i++) {
            Tab tab=tabs[i];
            var item=Add(x,U(6),tw-U(2),U(34),Path.GetFileName(tab.Path),tab.Path,()=>SelectTab(tab),0);
            item.Tab=tab; item.Active=tab==active;
            Add(x+tw-U(32),U(10),U(26),U(26),"\uE711","Закрыть вкладку",()=>Remove(tab),5).Tab=tab;
            x+=tw;
        }
        Add(x+U(4),U(8),U(29),U(29),"\uE710","Открыть PDF  ·  Ctrl+O",Choose);
        if (overflow) {
            Add(W-U(70),U(8),U(29),U(29),"\uE76B","Предыдущая вкладка",()=>Cycle(-1));
            Add(W-U(38),U(8),U(29),U(29),"\uE76C","Следующая вкладка",()=>Cycle(1));
        }
        int y=U(48), b=U(32);
        if (pdf!=null) {
            bool wide=W>=U(850);
            contentsButton=Add(U(9),y,wide?U(114):b,b,wide?"Оглавление":"\uE8FD",
                "Оглавление  ·  Ctrl+B",ToggleContents,wide?1:2).Box;
            int shift=contentsButton.Width+U(6);
            Add(shift+U(10),y,b,b,"\uE70E","Предыдущая страница  ·  ←",()=>Jump(active.Page-1));
            Add(shift+U(44),y,b,b,"\uE70D","Следующая страница  ·  →",()=>Jump(active.Page+1));
            numberBox=Add(shift+U(82),y+U(2),U(52),U(28),(active.Page+1).ToString(),"К странице  ·  Ctrl+G",GoTo,1).Box;
            Add(shift+U(135),y,U(64),b,"/ "+pdf.Count,"К странице  ·  Ctrl+G",GoTo,0);
            x=Math.Max(shift+U(192),(W-U(215))/2);
            Add(x,y,b,b,"\uE738","Уменьшить  ·  Ctrl −",()=>ZoomBy(1/1.15));
            Add(x+U(34),y,U(62),b,Math.Round(100*ScaleFor(active.Page)/dpi)+"%","Масштаб 100%  ·  Ctrl+1",()=>ZoomTo(1),1);
            Add(x+U(98),y,b,b,"\uE710","Увеличить  ·  Ctrl +",()=>ZoomBy(1.15));
            Add(x+U(144),y,b,b,"","По ширине  ·  Ctrl+2",()=>ZoomTo(-1)).Active=active.Zoom==-1;
            Add(x+U(180),y,b,b,"\uE7C3","Страница целиком  ·  Ctrl+0",()=>ZoomTo(-2)).Active=Whole;
            double span=Whole ? 1 : Math.Min(1,Area/(double)Length(active.Page));
            int th=Math.Min(Area,Math.Max(U(32),(int)(Area*span/pdf.Count)));
            double pos=Clamp((active.Page+active.Offset)/Math.Max(0.001,pdf.Count-span),1);
            if (th<Area) thumb=new Rectangle(W-U(9),TopY+(int)((Area-th)*pos),U(6),th);
        }
        for (int i=0;i<4;i++) {
            Paper m=(Paper)i;
            Add(W-U(193-i*34),y,b,b,"",names[i],()=>SetPaper(m)).Theme=i;
        }
        Add(W-U(43),y,b,b,"\uE740","Во весь экран  ·  F11",ToggleFull);
        if (error!=null) Add((W-U(190))/2,CenterY+U(88),U(190),U(46),"Открыть PDF","Ctrl+O",Choose,1).Primary=true;
    }

    static void Fill(Graphics g,Color color,Rectangle r,int radius=0)
    {
        using (var brush=new SolidBrush(color)) {
            if (radius<=0) { g.FillRectangle(brush,r); return; }
            int d=radius*2;
            using (var p=new GraphicsPath()) {
                p.AddArc(r.X,r.Y,d,d,180,90); p.AddArc(r.Right-d,r.Y,d,d,270,90);
                p.AddArc(r.Right-d,r.Bottom-d,d,d,0,90); p.AddArc(r.X,r.Bottom-d,d,d,90,90);
                p.CloseFigure(); g.FillPath(brush,p);
            }
        }
    }
    void Label(Graphics g,string s,int f,Color color,Rectangle r,bool left=false)
    {
        TextRenderer.DrawText(g,s,fonts[f],r,color,TextFormatFlags.NoPrefix|TextFormatFlags.SingleLine|
            TextFormatFlags.EndEllipsis|TextFormatFlags.VerticalCenter|TextFormatFlags.NoPadding|
            (left?TextFormatFlags.Left:TextFormatFlags.HorizontalCenter));
    }

    void DrawButton(Graphics g,Hit a)
    {
        Rectangle r=a.Box;
        bool hover=r.Contains(mouse);
        Color text=Ink;
        if (a.Primary) {
            Fill(g,C(hover?0x164739:0x23604f),r,U(9));
            Label(g,"\uE8E5",2,Color.White,new Rectangle(r.Left+U(21),r.Y,U(34),r.Height));
            r.X+=U(15); text=Color.White;
        } else if (a.Theme>=0) {
            bool selected=(int)mode==a.Theme;
            if (hover || selected && active==null) Fill(g,Hover,r,U(9));
            int x=r.X+(active==null?U(23):r.Width/2), y=r.Y+r.Height/2, radius=U(9);
            using (var brush=new SolidBrush(C(sheets[a.Theme])))
            using (var pen=new Pen(Color.FromArgb(110,Muted),1)) {
                g.FillEllipse(brush,x-radius,y-radius,radius*2,radius*2);
                g.DrawEllipse(pen,x-radius,y-radius,radius*2,radius*2);
                if (selected) {
                    int k=radius+U(3);
                    pen.Color=Accent; pen.Width=U(2);
                    g.DrawEllipse(pen,x-k,y-k,2*k,2*k);
                }
            }
            if (active==null) Label(g,a.Text,selected?1:0,selected?Accent:Muted,new Rectangle(r.X+U(44),r.Y,r.Width-U(45),r.Height),true);
            return;
        } else if (a.Tab!=null && a.Font==0) {
            if (a.Active || hover) Fill(g,a.Active?Bar:Hover,r,U(7));
            if (a.Active) Fill(g,Bar,new Rectangle(r.X,r.Bottom-U(9),r.Width,U(10)));
            Label(g,"\uE8A5",2,a.Active?Accent:Muted,new Rectangle(r.X+U(6),r.Y,U(28),r.Height));
            Label(g,a.Text,a.Active?1:0,a.Active?Ink:Muted,new Rectangle(r.X+U(38),r.Y,r.Width-U(74),r.Height),true);
            return;
        } else {
            if (a.Active || hover || r==numberBox || r==contentsButton) Fill(g,Hover,r,U(6));
            if (a.Active || r==contentsButton) text=Accent;
        }
        if (a.Text=="") {
            int x=r.Left+r.Width/2,y=r.Top+r.Height/2;
            using (var pen=new Pen(text,1.35f*dpi)) {
                g.DrawLine(pen,x-U(6),y,x+U(6),y);
                foreach (int sign in new[]{-1,1}) {
                    int end=x+U(6)*sign;
                    g.DrawLine(pen,end,y,x+U(3)*sign,y-U(3));
                    g.DrawLine(pen,end,y,x+U(3)*sign,y+U(3));
                    g.DrawLine(pen,x+U(9)*sign,y-U(7),x+U(9)*sign,y+U(7));
                }
            }
        } else Label(g,a.Text,a.Font,text,r);
    }

    void DrawBook(Graphics g)
    {
        var save=g.Save();
        g.TranslateTransform(W/2,CenterY-U(99)); g.ScaleTransform(dpi,dpi);
        using (var cover=new SolidBrush(C(0x245847)))
        using (var page=new SolidBrush(C(0xffedc5)))
        using (var pen=new Pen(C(0xb69763),1.5f))
        using (var ribbon=new SolidBrush(C(0xb85432))) {
            using (var shadow=new SolidBrush(Color.FromArgb(24,Ink))) g.FillEllipse(shadow,-80,34,160,10);
            for (int i=0;i<2;i++) {
                using (var p=new GraphicsPath()) {
                    p.AddBezier(0,-22,24,-36,50,-29,74,-23);
                    p.AddLine(74,-23,74,37); p.AddBezier(74,37,50,30,22,29,0,41);
                    p.CloseFigure(); g.FillPath(cover,p);
                }
                for (int k=0;k<3;k++) {
                    using (var p=new GraphicsPath()) {
                        p.AddBezier(0,-20-k*3,24,-37-k*3,46,-32-k*3,68-k*2,-26-k*3);
                        p.AddLine(68-k*2,-26-k*3,68-k*2,30-k*3);
                        p.AddBezier(68-k*2,30-k*3,46,24-k*3,22,22-k*3,0,36-k*2);
                        p.CloseFigure(); g.FillPath(page,p); g.DrawPath(pen,p);
                    }
                }
                for (int j=-14;j<=11;j+=8) g.DrawBezier(pen,12,j,25,j-6,39,j-7,52,j-4);
                g.ScaleTransform(-1,1);
            }
            g.FillPolygon(ribbon,new[]{new Point(34,-37),new Point(45,-36),new Point(45,9),new Point(39,4),new Point(34,9)});
        }
        g.Restore(save);
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        Graphics g=e.Graphics;
        g.SmoothingMode=SmoothingMode.AntiAlias;
        g.Clear(active==null?Bar:Ground);
        if (active==null) {
            DrawBook(g);
            Label(g,"Перетащите PDF сюда",3,Ink,new Rectangle(0,CenterY-U(38),W,U(46)));
            Label(g,"Каждый файл откроется в своей вкладке",4,Muted,new Rectangle(0,CenterY+U(9),W,U(30)));
        } else {
            if (!full) {
                Fill(g,Hover,new Rectangle(0,0,W,U(40)));
                Fill(g,Bar,new Rectangle(0,U(40),W,TopY-U(40)));
                Fill(g,Border,new Rectangle(0,TopY-1,W,1));
            }
            if (pdf==null) {
                Label(g,error==null?"Открываю…":"Не удалось открыть PDF",3,Ink,new Rectangle(0,CenterY,W,U(48)));
                if (error!=null) Label(g,error,4,Muted,new Rectangle(0,CenterY+U(46),W,U(32)));
            } else {
                var state=g.Save();
                g.SetClip(new Rectangle(0,TopY,W,Area),CombineMode.Intersect);
                foreach (var t in visible) {
                    if (!t.Screen.IntersectsWith(e.ClipRectangle)) continue;
                    if (t.Image==null) {
                        Fill(g,C(sheets[(int)mode]),t.Screen);
                        if (t.Failed) Label(g,"Не удалось показать страницу",0,Ink,t.Screen);
                    } else g.DrawImageUnscaled(t.Image,t.Screen.Location);
                }
                DrawSelection(g);
                g.Restore(state);
                if (!thumb.IsEmpty) Fill(g,Color.FromArgb(145,Muted),thumb,U(3));
            }
        }
        foreach (var a in buttons) if (a.Box.IntersectsWith(e.ClipRectangle)) DrawButton(g,a);
        if (draggingFile) {
            Fill(g,Color.FromArgb(235,Bar),ClientRectangle);
            Label(g,"Отпустите, чтобы открыть PDF",3,Accent,ClientRectangle);
            using (var pen=new Pen(Accent,U(2)) {DashStyle=DashStyle.Dash})
                g.DrawRectangle(pen,U(14),U(14),W-U(28),H-U(28));
        }
    }
}
