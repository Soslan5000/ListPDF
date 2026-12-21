using System;
using System.Collections.Generic;
using System.Drawing;
using System.Windows.Forms;
using System.Threading.Tasks;

sealed partial class Reader
{
    Panel contents;
    TreeView chapters;
    TextBox filter;
    List<Pdf.Section> outline;
    Rectangle contentsButton;
    AutoContents generated;
    bool finding;

    async void FindContents(int token,Pdf document)
    {
        finding=true;
        var builder=new AutoContents(document);
        List<Pdf.Section> items;
        try { items=await Task.Run(()=>builder.Build(()=>token!=version)); }
        catch (Exception) { items=new List<Pdf.Section>(); }
        if (token!=version || document!=pdf || items==null) return;
        generated=builder;
        outline=items;
        finding=false;
        if (contents!=null) FillChapters();
    }

    void HideContents()
    {
        if (contents==null) return;
        contents.Dispose();
        contents=null; chapters=null; filter=null;
        if (!closing) { Focus(); Invalidate(); }
    }

    void ToggleContents()
    {
        if (contents!=null) { HideContents(); return; }
        if (pdf==null) return;
        if (outline==null) outline=pdf.HasContents ? pdf.Contents() : new List<Pdf.Section>();
        input.Hide();
        int width=Math.Min(U(365),W-U(20));
        contents=new Panel { Bounds=new Rectangle(U(8),TopY,width,Math.Min(U(555),Area-U(10))),
            BackColor=Bar,ForeColor=Ink };
        filter=new TextBox { BorderStyle=BorderStyle.None,Font=fonts[0],BackColor=Hover,
            ForeColor=Ink,Location=new Point(U(78),U(51)),Width=width-U(100),AccessibleName="Поиск по оглавлению" };
        chapters=new TreeView {
            Bounds=new Rectangle(U(8),U(84),width-U(16),contents.Height-U(94)),
            Font=fonts[0],BackColor=Bar,ForeColor=Ink,BorderStyle=BorderStyle.None,
            ShowLines=false,FullRowSelect=true,HideSelection=false,ShowNodeToolTips=true,
            DrawMode=TreeViewDrawMode.OwnerDrawText,ItemHeight=U(32),Indent=U(17),
            AccessibleName="Главы и разделы"
        };
        contents.Paint+=(s,e)=>{
            var g=e.Graphics;
            using (var pen=new Pen(Border)) g.DrawRectangle(pen,0,0,width-1,contents.Height-1);
            Label(g,pdf.HasContents?"Оглавление":"Оглавление  ·  Авто",1,Ink,new Rectangle(U(18),0,width-U(70),U(42)),true);
            Label(g,"\uE711",5,Muted,new Rectangle(width-U(43),0,U(40),U(42)));
            Fill(g,Hover,new Rectangle(U(12),U(42),width-U(24),U(32)),U(7));
            Label(g,"Поиск",0,Muted,new Rectangle(U(21),U(42),U(55),U(32)),true);
            if (chapters.Nodes.Count==0)
                Label(g,finding?"Ищу главы и разделы…":outline.Count==0?"Не удалось определить главы":"Разделы не найдены",0,Muted,
                    new Rectangle(0,U(99),width,U(35)));
        };
        contents.MouseDown+=(s,e)=>{ if (e.X>width-U(43) && e.Y<U(42)) HideContents(); };
        chapters.DrawNode+=DrawChapter;
        chapters.NodeMouseClick+=(s,e)=>{
            if (e.Button==MouseButtons.Left && e.X>=e.Node.Bounds.Left) Visit(e.Node);
        };
        filter.TextChanged+=(s,e)=>FillChapters();
        contents.Controls.AddRange(new Control[]{filter,chapters});
        Controls.Add(contents);
        contents.BringToFront();
        FillChapters();
        filter.Focus();
        Invalidate();
    }

    void DrawChapter(object sender,DrawTreeNodeEventArgs e)
    {
        var section=(Pdf.Section)e.Node.Tag;
        var row=e.Bounds;
        row.Width=chapters.ClientSize.Width-row.X;
        if (row.Width<=0) return;
        bool selected=e.Node.IsSelected;
        Fill(e.Graphics,selected?Hover:Bar,row);
        int right=section.Page>=0?U(48):U(5);
        Label(e.Graphics,section.Title,e.Node.Level==0?1:0,selected?Accent:Ink,
            new Rectangle(row.Left+U(5),row.Y,Math.Max(1,row.Width-right-U(6)),row.Height),true);
        if (section.Page>=0)
            Label(e.Graphics,(section.Page+1).ToString(),0,Muted,new Rectangle(row.Right-right,row.Y,right,row.Height));
    }

    void FillChapters()
    {
        string query=filter.Text.Trim();
        TreeNode current=null;
        var roots=MakeNodes(outline,query,ref current);
        chapters.BeginUpdate();
        chapters.Nodes.Clear();
        chapters.Nodes.AddRange(roots.ToArray());
        if (query.Length>0 && roots.Count>0) {
            chapters.ExpandAll();
            chapters.TopNode=roots[0];
        }
        chapters.SelectedNode=current ?? (roots.Count>0 ? roots[0] : null);
        if (chapters.SelectedNode!=null) chapters.SelectedNode.EnsureVisible();
        chapters.EndUpdate();
        chapters.Visible=roots.Count>0;
        contents.Invalidate();
    }

    List<TreeNode> MakeNodes(List<Pdf.Section> sections,string query,ref TreeNode current)
    {
        var nodes=new List<TreeNode>();
        foreach (var s in sections) {
            var node=new TreeNode(s.Title) { Tag=s,ToolTipText=s.Title };
            bool match=s.Title.IndexOf(query,StringComparison.CurrentCultureIgnoreCase)>=0;
            if (query.Length>0 && current==null && match) current=node;
            if (query.Length==0 && s.Page>=0 && s.Page<=active.Page &&
                (current==null || s.Page>=((Pdf.Section)current.Tag).Page)) current=node;
            if (s.Children.Count>0) node.Nodes.AddRange(MakeNodes(s.Children,query,ref current).ToArray());
            if (node.Nodes.Count>0 || match) nodes.Add(node);
        }
        return nodes;
    }

    void Visit(TreeNode node)
    {
        if (node==null) return;
        var s=(Pdf.Section)node.Tag;
        if (s.Page<0) { node.Toggle(); return; }
        HideContents();
        Follow(s);
    }

    void Follow(Pdf.Section s)
    {
        Jump(s.Page);
        if (pdf==null || Whole || !s.Top.HasValue) return;
        // PDF coordinates are measured in points up from the lower left.
        double offset=1-s.Top.Value*96.0/72/Natural(s.Page).Height;
        if (offset>0 && offset<1) {
            active.Offset=Math.Max(0,(offset*Dimensions(s.Page).Height-U(22))/Length(s.Page));
            RefreshView();
        }
    }
}
