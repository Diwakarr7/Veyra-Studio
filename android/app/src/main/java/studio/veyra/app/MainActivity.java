package studio.veyra.app;
import android.app.Activity;
import android.os.Bundle;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;

public final class MainActivity extends Activity {
 private static native String nativeCoreStatus();
 private static native int[] nativePalette(String json);
 private static native String nativeSettings(String theme,String accent,int scale,boolean compact);
 private static native String nativeWorkspaces();
 private SharedPreferences prefs;
 private String theme="Midnight",accent="Violet",workspace="Projects";
 private int scale=100; private boolean compact=false;
 private int[] colors; private LinearLayout root,body;
 private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
 @Override public void onCreate(Bundle state){super.onCreate(state);
  try{System.loadLibrary("veyra_android");prefs=getSharedPreferences("appearance",MODE_PRIVATE);
   JSONObject j=new JSONObject(prefs.getString("settings","{}"));theme=j.optString("theme","Midnight");accent=j.optString("accent","Violet");scale=j.optInt("scale",100);compact=j.optBoolean("compact",false);
   if(state!=null)workspace=state.getString("workspace","Projects");render();
  }catch(Exception|LinkageError e){TextView v=new TextView(this);v.setText("Veyra Studio: startup error");setContentView(v);}
 }
 @Override protected void onSaveInstanceState(Bundle out){out.putString("workspace",workspace);super.onSaveInstanceState(out);}
 private void save(){prefs.edit().putString("settings",nativeSettings(theme,accent,scale,compact)).apply();render();}
 private GradientDrawable bg(int c,int radius){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(radius));return g;}
 private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
 private TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setTextSize(size*scale/100f);t.setPadding(dp(12),dp(compact?6:10),dp(12),dp(compact?6:10));return t;}
 private TextView action(String s,boolean active,Runnable r){TextView t=label(s,15,active?colors[4]:colors[2]);t.setBackground(bg(colors[1],12));t.setGravity(Gravity.CENTER_VERTICAL);t.setMinHeight(dp(48));t.setOnClickListener(v->r.run());t.setFocusable(true);return t;}
 private void render(){
  colors=nativePalette(nativeSettings(theme,accent,scale,compact));if(colors==null||colors.length!=5)throw new IllegalStateException("palette");
  root=column();root.setBackgroundColor(colors[0]);root.setPadding(dp(16),dp(12),dp(16),dp(12));
  root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(dp(16)+insets.getSystemWindowInsetLeft(),dp(12)+insets.getSystemWindowInsetTop(),dp(16)+insets.getSystemWindowInsetRight(),dp(12)+insets.getSystemWindowInsetBottom());return insets;});
  setContentView(root);root.requestApplyInsets();
  root.addView(label("VEYRA  /  STUDIO",22,colors[4]));root.addView(label(nativeCoreStatus()+"  ·  Workspace preview",13,colors[3]));
  boolean wide=getResources().getConfiguration().screenWidthDp>=700;
  LinearLayout content=new LinearLayout(this);content.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
  LinearLayout nav=column();String[] names=nativeWorkspaces().split("\\|");
  if(wide){content.addView(nav,new LinearLayout.LayoutParams(dp(190),-1));}else{HorizontalScrollView scroll=new HorizontalScrollView(this);nav.setOrientation(LinearLayout.HORIZONTAL);scroll.addView(nav);content.addView(scroll,new LinearLayout.LayoutParams(-1,-2));}
  for(String n:names){TextView t=action(n,n.equals(workspace),()->{workspace=n;render();});LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(wide?-1:-2,-2);lp.setMargins(dp(3),dp(3),dp(3),dp(3));nav.addView(t,lp);}
  ScrollView scroll=new ScrollView(this);body=column();body.setPadding(dp(12),dp(4),dp(12),dp(8));scroll.addView(body);content.addView(scroll,wide?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,0,1));
  body.addView(label(workspace,28,colors[2]));
  if(workspace.equals("Settings"))settings();else if(workspace.equals("Projects")){body.addView(label("Your creative workspace",20,colors[2]));body.addView(label("Project creation and management arrive in Phase 4. No projects are stored by this preview.",15,colors[3]));}else{body.addView(label("Workspace reserved for "+workspace,18,colors[2]));body.addView(label("Editing engine integration is not available in this build.",15,colors[3]));}
 }
 private void choice(String heading,String[] options,String current,java.util.function.Consumer<String> cb){body.addView(label(heading,17,colors[2]));LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);for(String item:options){TextView t=action(item,item.equals(current),()->cb.accept(item));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(4);row.addView(t,p);}body.addView(row);}
 private void settings(){choice("Theme",new String[]{"Midnight","Amoled","Light"},theme,v->{theme=v;save();});choice("Accent",new String[]{"Violet","Blue","Teal","Rose"},accent,v->{accent=v;save();});choice("Interface scale",new String[]{"85","100","115","130"},Integer.toString(scale),v->{scale=Integer.parseInt(v);save();});Switch toggle=new Switch(this);toggle.setText("Compact spacing");toggle.setTextColor(colors[2]);toggle.setChecked(compact);toggle.setOnCheckedChangeListener((b,c)->{compact=c;save();});body.addView(toggle);body.addView(action("Reset appearance",false,()->{theme="Midnight";accent="Violet";scale=100;compact=false;save();}));}
}
