using System;
using System.Drawing;
using System.Windows.Forms;

sealed partial class Reader
{
    bool panning, scrolling;
    Point? linkStart;
    int grip;
    void Cycle(int step) { if (tabs.Count>1) SelectTab(tabs[(Index+step+tabs.Count)%tabs.Count]); }
    void GoTo()
    {
        if (pdf==null) return;
        if (full) ToggleFull();
        input.BackColor=Hover;
        input.ForeColor=Ink;
        input.Width=numberBox.Width-U(4);
        input.Location=new Point(numberBox.X+U(2),numberBox.Y+(numberBox.Height-input.Height)/2);
        input.Text=(active.Page+1).ToString();
        input.Show(); input.Focus(); input.SelectAll();
    }

    protected override bool ProcessCmdKey(ref Message msg,Keys key)
    {
        if (key==(Keys.Control|Keys.B)) { ToggleContents(); return true; }
        if (contents!=null) {
            if (key==Keys.Escape) { HideContents(); return true; }
            if (key==Keys.Enter) { Visit(chapters.SelectedNode); return true; }
            if (key==Keys.Down && filter.Focused) { chapters.Focus(); return true; }
            if (key==Keys.Up || key==Keys.Down || key==Keys.Left || key==Keys.Right ||
                key==Keys.PageUp || key==Keys.PageDown || key==Keys.Home || key==Keys.End ||
                key==Keys.Space || key==(Keys.Shift|Keys.Space)) return base.ProcessCmdKey(ref msg,key);
        }
        if (input.Visible) {
            if (key==Keys.Escape || key==Keys.Enter) {
                int n;
                input.Hide(); Focus();
                if (key==Keys.Enter && int.TryParse(input.Text,out n) && n>0) Jump(n-1);
                return true;
            }
            return base.ProcessCmdKey(ref msg,key);
        }
        switch (key) {
            case Keys.Control|Keys.C: case Keys.Control|Keys.Insert: CopySelection(); break;
            case Keys.Control|Keys.O: case Keys.Control|Keys.T: Choose(); break;
            case Keys.Control|Keys.W: if (active!=null) Remove(active); break;
            case Keys.Control|Keys.Tab: Cycle(1); break;
            case Keys.Control|Keys.Shift|Keys.Tab: Cycle(-1); break;
            case Keys.Escape: if (selected) ClearSelection(); else if (full) ToggleFull(); break;
            case Keys.F11: ToggleFull(); break;
            case Keys.Control|Keys.G: GoTo(); break;
            case Keys.Control|Keys.D0: ZoomTo(-2); break;
            case Keys.Control|Keys.D1: ZoomTo(1); break;
            case Keys.Control|Keys.D2: ZoomTo(-1); break;
            case Keys.Control|Keys.Add: case Keys.Control|Keys.Oemplus: ZoomBy(1.15); break;
            case Keys.Control|Keys.Subtract: case Keys.Control|Keys.OemMinus: ZoomBy(1/1.15); break;
            case Keys.Left: case Keys.PageUp: if (pdf!=null) Jump(active.Page-1); break;
            case Keys.Right: case Keys.PageDown: if (pdf!=null) Jump(active.Page+1); break;
            case Keys.Up: ScrollBy(-U(58)); break;
            case Keys.Down: ScrollBy(U(58)); break;
            case Keys.Space: ScrollBy(Area-U(55)); break;
            case Keys.Shift|Keys.Space: ScrollBy(U(55)-Area); break;
            case Keys.Home: Jump(0); break;
            case Keys.End: if (pdf!=null) Jump(pdf.Count-1); break;
            default: return base.ProcessCmdKey(ref msg,key);
        }
        return true;
    }

    protected override void OnMouseWheel(MouseEventArgs e)
    {
        if (contents!=null) return;
        if (e.Delta==0) return;
        if (ModifierKeys.HasFlag(Keys.Control)) ZoomBy(Math.Pow(1.15,e.Delta/120.0));
        else if (!full && e.Y<U(40)) Cycle(-Math.Sign(e.Delta));
        else ScrollBy(-U(108*e.Delta/120.0));
    }
    Hit FindHit(Point p) { return buttons.FindLast(a=>a.Box.Contains(p)); }

    void DragScroll(int y)
    {
        double ratio=Clamp((y-TopY-grip)/(double)Math.Max(1,Area-thumb.Height),1);
        double value=ratio*(pdf.Count-(Whole?1:Math.Min(1,Area/(double)Length(active.Page))));
        active.Page=(int)(Whole?Math.Round(value):value);
        active.Offset=Whole?0:value-active.Page;
        RefreshView();
    }

    protected override void OnMouseDown(MouseEventArgs e)
    {
        linkStart=null;
        if (contents!=null) {
            HideContents();
            if (contentsButton.Contains(e.Location) || e.Y>=TopY) return;
        }
        input.Hide(); Focus();
        mouse=e.Location;
        var a=FindHit(mouse);
        if (a!=null) {
            if (e.Button==MouseButtons.Middle && a.Tab!=null) Remove(a.Tab);
            else if (e.Button==MouseButtons.Left) { tips.SetToolTip(this,null); a.Click(); }
        } else if (pdf!=null && e.Y>=TopY && e.Button==MouseButtons.Middle) {
            panning=!Whole; Capture=panning;
            if (panning) Cursor=Cursors.SizeAll;
        } else if (pdf!=null && e.Y>=TopY && e.Button==MouseButtons.Right && selected) {
            var menu=new ContextMenuStrip();
            menu.Items.Add("Копировать     Ctrl+C",null,(s,a0)=>CopySelection());
            menu.Closed+=(s,a0)=>menu.Dispose();
            menu.Show(this,e.Location);
        } else if (pdf!=null && e.Y>=TopY && e.Button==MouseButtons.Left) {
            if (!thumb.IsEmpty && e.X>=W-U(13)) {
                scrolling=true; grip=thumb.Contains(e.Location)?e.Y-thumb.Y:thumb.Height/2;
                DragScroll(e.Y);
            } else {
                selected=false;
                linkStart=e.Location;
                selecting=FindText(e.Location,false,out start);
                end=start;
                Invalidate();
            }
            Capture=selecting || scrolling;
        }
    }
    protected override void OnMouseCaptureChanged(EventArgs e)
    {
        if (!Capture) scrolling=panning=selecting=false;
        base.OnMouseCaptureChanged(e);
    }
    protected override void OnMouseUp(MouseEventArgs e)
    {
        Capture=false; scrolling=panning=selecting=false;
        Cursor=Cursors.Default;
        if (!linkStart.HasValue || pdf==null || e.Button!=MouseButtons.Left) return;
        linkStart=null;
        var t=visible.Find(v=>v.Screen.Contains(e.Location));
        if (t==null || e.Y<TopY) return;
        var target=pdf.LinkAt(t.Page,t.Size,e.X-t.Screen.X+t.Part.X,e.Y-t.Screen.Y+t.Part.Y);
        if (target==null && generated!=null)
            target=generated.At(t.Page,(e.Y-t.Screen.Y+t.Part.Y)/(float)t.Size.Height);
        if (target!=null) Follow(target);
    }
    protected override void OnMouseMove(MouseEventArgs e)
    {
        Point before=mouse; mouse=e.Location;
        if (linkStart.HasValue && (Math.Abs(e.X-linkStart.Value.X)>U(3) || Math.Abs(e.Y-linkStart.Value.Y)>U(3)))
            linkStart=null;
        if (scrolling && pdf!=null) { DragScroll(e.Y); return; }
        if (selecting && pdf!=null) {
            Cursor=Cursors.IBeam;
            Mark to;
            if (!linkStart.HasValue && FindText(e.Location,true,out to) && (!selected || to.CompareTo(end)!=0)) {
                end=to; selected=true; Invalidate();
            }
            return;
        }
        if (panning && pdf!=null) {
            active.Pan+=e.X-before.X;
            if (e.Y==before.Y) RefreshView();
            else ScrollBy(before.Y-e.Y);
            return;
        }
        var prev=FindHit(before); var hit=FindHit(mouse);
        Cursor=hit!=null || (!thumb.IsEmpty && e.X>=W-U(13))?Cursors.Hand:
            e.Y>=TopY && visible.Exists(t=>t.Screen.Contains(e.Location))?Cursors.IBeam:Cursors.Default;
        if (prev!=hit) {
            if (prev!=null) Invalidate(prev.Box);
            if (hit!=null) Invalidate(hit.Box);
            tips.SetToolTip(this,hit==null?null:hit.Tip);
        }
    }
    protected override void OnMouseLeave(EventArgs e)
    {
        if (Capture) return;
        mouse=new Point(-1,-1); Invalidate(); base.OnMouseLeave(e);
    }
    protected override void OnMouseDoubleClick(MouseEventArgs e)
    {
        if (pdf!=null && e.Y>=TopY && e.Button==MouseButtons.Left) {
            Mark word;
            if (FindText(e.Location,false,out word)) SelectWord(word);
            else ToggleFull();
        }
    }
}
