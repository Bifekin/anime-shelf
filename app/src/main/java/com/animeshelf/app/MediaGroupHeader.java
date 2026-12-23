package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.text.TextUtils;
import android.widget.AbsListView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** Full-width section heading used by media thumbnail grids. */
public class MediaGroupHeader extends LinearLayout {
    public static final int HEIGHT_DP=34, REVIEW_HEIGHT_DP=48;
    private int badges;
    private int surface;
    private final TextView title,count;
    private final LinearLayout leftArea;
    private LinearLayout rightActions;
    private TextView btnStack,btnIgnore,check;
    private TextView crossDirectory,identical,sameName;
    private String appendLabel,shortAppendLabel;

    public MediaGroupHeader(Context context){
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(context,10),0,Ui.dp(context,10),0);
        setLayoutParams(new AbsListView.LayoutParams(-1,Ui.dp(context,HEIGHT_DP)));
        setAccessibilityHeading(true);
        leftArea=new LinearLayout(context);
        leftArea.setGravity(Gravity.CENTER_VERTICAL);
        addView(leftArea,new LayoutParams(0,-1,1));
        title=new TextView(context);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(14);
        leftArea.addView(title,new LayoutParams(0,-2,1));
        count=new TextView(context);
        count.setSingleLine();
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setTextSize(12);
        count.setPaddingRelative(Ui.dp(context,4),0,0,0);
        leftArea.addView(count);
        bindSurface(GalleryPalette.toolbar(context));
    }

    private void bindSurface(int color){
        surface=color;
        Ui.themePanel(this,surface);
        title.setTextColor(Color.WHITE);
        count.setTextColor(0xd9ffffff);
        Ui.themeText(title,surface);
        Ui.themeText(count,surface);
        if(rightActions!=null){
            ActionStyle.similarAction(btnStack,true);
            ActionStyle.similarAction(btnIgnore,false);
            Ui.themeText(btnIgnore,surface);
            check.setTextColor(Color.WHITE);
            Ui.themeText(check,surface);
        }
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        // The grid shares holders across windows. The holder's context is intentionally
        // application-scoped; read the current host's palette without retaining that host.
        if(getParent() instanceof android.view.View parent && parent.getContext() instanceof BaseGalleryActivity host){
            int next=GalleryPalette.toolbar(host);
            if(surface!=next)bindSurface(next);
        }
    }

    public void review(boolean active,boolean selecting,int picked,int total,
                       OnClickListener select,OnClickListener stack,OnClickListener ignore){
        var params=getLayoutParams();
        int height=Ui.dp(getContext(),active?REVIEW_HEIGHT_DP:HEIGHT_DP);
        if(params!=null&&params.height!=height){
            params.height=height;
            setLayoutParams(params);
        }
        setOnClickListener(null);
        setClickable(false);
        if(active){
            setOnLongClickListener(select==null?null:v->{select.onClick(v);return true;});
            setLongClickable(select!=null);
        }
        if(!active&&rightActions==null)return;
        if(rightActions==null)createActions();
        rightActions.setVisibility(active?VISIBLE:GONE);
        if(active)btnStack.setText(appendLabel==null?"堆叠":"补入");
        btnStack.setVisibility(active&&!selecting?VISIBLE:GONE);
        btnIgnore.setVisibility(active&&!selecting?VISIBLE:GONE);
        btnStack.setOnClickListener(active&&!selecting?stack:null);
        btnIgnore.setOnClickListener(active&&!selecting?ignore:null);
        check.setVisibility(active&&selecting?VISIBLE:GONE);
        if(active&&selecting){
            check.setText(picked==0?"☐":picked>=total?"☑":"⊟");
            check.setContentDescription("已选 "+picked+" / "+total+" 张");
        }
    }

    /** Leave the two quick buttons to their own touch listeners. */
    public boolean quickActionAt(float x){
        return rightActions!=null&&rightActions.getVisibility()==VISIBLE&&btnStack.getVisibility()==VISIBLE
                &&x>=rightActions.getX()&&x<rightActions.getX()+rightActions.getWidth();
    }

    public void setRestoreIgnored(boolean restore){
        if(btnIgnore!=null)btnIgnore.setText(restore?"取消忽略":"忽略");
    }

    private void createActions(){
        Context c=getContext();
        rightActions=new LinearLayout(c);
        rightActions.setGravity(Gravity.CENTER_VERTICAL);
        rightActions.setBaselineAligned(false);
        LayoutParams params=new LayoutParams(-2,-1);
        params.setMarginStart(Ui.dp(c,8));
        addView(rightActions,params);
        btnStack=action(c,"堆叠",true);
        btnIgnore=action(c,"忽略",false);
        check=new TextView(c);
        check.setTextSize(18);
        check.setTextColor(Color.WHITE);
        Ui.themeText(check,surface);
        rightActions.addView(check);
    }

    private TextView action(Context c,String label,boolean primary){

        TextView button=new TextView(c){
            @Override public CharSequence getAccessibilityClassName(){return android.widget.Button.class.getName();}
        };
        button.setText(label);
        ActionStyle.similarAction(button,primary);
        if(!primary)Ui.themeText(button,surface);
        button.setFocusable(true);
        LayoutParams lp=new LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);
        if(!primary)lp.setMarginStart(Ui.dp(c,8));
        rightActions.addView(button,lp);
        return button;
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        if((crossDirectory!=null||appendLabel!=null)&&MeasureSpec.getMode(widthSpec)!=MeasureSpec.UNSPECIFIED){
            int free=MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
            boolean buttons=rightActions!=null&&rightActions.getVisibility()==VISIBLE;
            if(buttons){
                rightActions.measure(MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED),heightSpec);
                free-=rightActions.getMeasuredWidth()+Ui.dp(getContext(),8);
            }
            if(appendLabel!=null){
                int room=free-Ui.dp(getContext(),62)-count.getPaddingStart()-count.getPaddingEnd();
                String label=count.getPaint().measureText(appendLabel)<=room?appendLabel:shortAppendLabel;
                if(!label.contentEquals(count.getText()))count.setText(label);
            }
            if(crossDirectory!=null){
                int heading=Ui.dp(getContext(),78);
                if(buttons||appendLabel!=null)heading=Math.max(heading,
                        (int)Math.ceil(title.getPaint().measureText(title.getText(),0,title.length()))
                        +(int)Math.ceil(count.getPaint().measureText(count.getText(),0,count.length()))
                        +count.getPaddingStart()+count.getPaddingEnd());
                free=fit(identical,Models.MediaItem.IDENTICAL,free-heading);
                free=fit(crossDirectory,Models.MediaItem.CROSS_DIRECTORY,free);
                fit(sameName,Models.MediaItem.SAME_NAME,free);
            }
        }
        super.onMeasure(widthSpec,heightSpec);
    }

    private int fit(TextView badge,int flag,int free){
        int width=(int)Math.ceil(badge.getPaint().measureText(badge.getText().toString()))+Ui.dp(getContext(),12);
        boolean show=(badges&flag)!=0&&width<=free;
        badge.setVisibility(show?VISIBLE:GONE);
        return show?free-width:free;
    }

    public void bind(String heading,int total,String action){
        bind(heading,total,action,0);
    }

    public void bind(String heading,int total,String action,int flags){
        bind(heading,total,action,flags,0);
    }

    public void bind(String heading,int total,String action,int flags,int existing){
        title.setText(heading);
        boolean append=existing>0&&existing<total;
        appendLabel=append?"已有 "+existing+" · 新增 "+(total-existing):null;
        shortAppendLabel=append?existing+" +"+(total-existing):null;
        count.setPaddingRelative(count.getPaddingStart(),0,append?Ui.dp(getContext(),2):0,0);
        count.setText(append?appendLabel:String.format(Locale.getDefault(),"%d",total));
        badges=flags;
        boolean cross=(flags&Models.MediaItem.CROSS_DIRECTORY)!=0;
        boolean exact=(flags&Models.MediaItem.IDENTICAL)!=0;
        boolean duplicateName=(flags&Models.MediaItem.SAME_NAME)!=0;
        if((cross||exact||duplicateName)&&crossDirectory==null){
            crossDirectory=statusBadge("跨目录",0xfffef3c7,0xff854d0e);
            identical=statusBadge("完全同图",0xffd1fae5,0xff065f46);
            sameName=statusBadge("同名",0xffe0e7ff,0xff3730a3);
        }
        if(crossDirectory!=null){
            crossDirectory.setVisibility(cross?VISIBLE:GONE);
            identical.setVisibility(exact?VISIBLE:GONE);
            sameName.setVisibility(duplicateName?VISIBLE:GONE);
        }
        setContentDescription(heading+"，"+total+" 项"+(append?"，"+appendLabel:"")+(cross?"，跨目录":"")
                +(exact?"，完全同图":"")+(duplicateName?"，同名":"")+action);
    }

    private TextView statusBadge(String label,int background,int textColor){
        Context context=getContext();
        TextView badge=new TextView(context);
        badge.setText(label);
        badge.setMaxLines(1);
        badge.setIncludeFontPadding(false);
        badge.setGravity(Gravity.CENTER);
        badge.setTextSize(12);
        badge.setTextColor(textColor);
        badge.setMinHeight(Ui.dp(context,18));
        int inset=Ui.dp(context,4);
        badge.setPadding(inset,0,inset,0);
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Ui.bg(badge,background,5);
        LayoutParams lp=new LayoutParams(-2,-2);
        lp.setMarginStart(inset);
        leftArea.addView(badge,lp);
        return badge;
    }
}
