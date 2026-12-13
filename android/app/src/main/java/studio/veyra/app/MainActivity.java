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
 private static native String nativeProjects(String path,String request);
 private long selectedProject=0; private String filter="All", query="";
 private SharedPreferences prefs;
 private String theme="Midnight",accent="Violet",workspace="Projects";
 private int scale=100; private boolean compact=false;
 private int[] colors; private LinearLayout root,body;
 private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
 @Override public void onCreate(Bundle state){super.onCreate(state);
  try{System.loadLibrary("veyra_android");prefs=getSharedPreferences("appearance",MODE_PRIVATE);
   JSONObject j=new JSONObject(prefs.getString("settings","{}"));theme=j.optString("theme","Midnight");accent=j.optString("accent","Violet");scale=j.optInt("scale",100);compact=j.optBoolean("compact",false);
   if(state!=null){workspace=state.getString("workspace","Projects");selectedProject=state.getLong("selectedProject");}render();
  }catch(Exception|LinkageError e){TextView v=new TextView(this);v.setText("Veyra Studio: startup error");setContentView(v);}
 }
 @Override protected void onSaveInstanceState(Bundle out){out.putString("workspace",workspace);out.putLong("selectedProject",selectedProject);super.onSaveInstanceState(out);}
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
  if(workspace.equals("Settings"))settings();else if(workspace.equals("Projects")){projectsHub();}else{if(selectedProject!=0)body.addView(label("Active project #"+selectedProject,18,colors[2]));body.addView(label("Workspace reserved for "+workspace,18,colors[2]));body.addView(label("Editing engine integration is not available in this build.",15,colors[3]));}
 }
 private void choice(String heading,String[] options,String current,java.util.function.Consumer<String> cb){body.addView(label(heading,17,colors[2]));LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);for(String item:options){TextView t=action(item,item.equals(current),()->cb.accept(item));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(4);row.addView(t,p);}body.addView(row);}
 private void settings(){choice("Theme",new String[]{"Midnight","Amoled","Light"},theme,v->{theme=v;save();});choice("Accent",new String[]{"Violet","Blue","Teal","Rose"},accent,v->{accent=v;save();});choice("Interface scale",new String[]{"85","100","115","130"},Integer.toString(scale),v->{scale=Integer.parseInt(v);save();});Switch toggle=new Switch(this);toggle.setText("Compact spacing");toggle.setTextColor(colors[2]);toggle.setChecked(compact);toggle.setOnCheckedChangeListener((b,c)->{compact=c;save();});body.addView(toggle);body.addView(action("Reset appearance",false,()->{theme="Midnight";accent="Violet";scale=100;compact=false;save();}));}

 private JSONObject callProjects(String action,long id,String name,int w,int h,int fps){
  try{JSONObject req=new JSONObject();req.put("action",action);req.put("id",id);req.put("name",name);req.put("width",w);req.put("height",h);req.put("fps",fps);
  JSONObject result=new JSONObject(nativeProjects(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),req.toString()));
  if(result.has("error")){Toast.makeText(this,result.getString("error"),Toast.LENGTH_LONG).show();return null;}return result;
  }catch(Exception e){Toast.makeText(this,"Project operation failed",Toast.LENGTH_LONG).show();return null;}
 }
 private void mutate(String action,long id,String name){if(callProjects(action,id,name,0,0,0)!=null){if(action.equals("delete")&&selectedProject==id)selectedProject=0;render();}}
 private void nameDialog(String title,String initial,java.util.function.Consumer<String> accept){EditText input=new EditText(this);input.setSingleLine(true);input.setText(initial);new android.app.AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->accept.accept(input.getText().toString())).show();}
 private void createProject(){
  LinearLayout form=column();form.setPadding(dp(20),dp(8),dp(20),dp(8));EditText name=new EditText(this);name.setHint("Project name");name.setText("Untitled Project");form.addView(name);
  Spinner size=new Spinner(this);String[] sizes={"1920 × 1080","1080 × 1920","3840 × 2160","2160 × 3840","1080 × 1080","2560 × 1440"};size.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,sizes));form.addView(size);
  Spinner fps=new Spinner(this);String[] rates={"24","30","60","120"};fps.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,rates));fps.setSelection(1);form.addView(fps);
  new android.app.AlertDialog.Builder(this).setTitle("New project").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Create",(d,v)->{String[] dimensions=sizes[size.getSelectedItemPosition()].split(" × ");JSONObject result=callProjects("create",0,name.getText().toString(),Integer.parseInt(dimensions[0]),Integer.parseInt(dimensions[1]),Integer.parseInt(rates[fps.getSelectedItemPosition()]));if(result!=null)render();}).show();
 }
 private void projectsHub(){
  body.addView(label("Your creative workspace",20,colors[2]));body.addView(action("+ New project",true,this::createProject));
  LinearLayout tabs=new LinearLayout(this);HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.addView(tabs);body.addView(scroll);for(String f:new String[]{"All","Favorites","Archived","Trash"})tabs.addView(action(f,f.equals(filter),()->{filter=f;render();}));
  EditText search=new EditText(this);search.setSingleLine(true);search.setHint("Search projects");search.setTextColor(colors[2]);search.setHintTextColor(colors[3]);search.setText(query);body.addView(search);
  LinearLayout cards=column();body.addView(cards);
  JSONObject data=callProjects("list",0,"",0,0,0);if(data==null){cards.addView(label("Project catalog unavailable. Existing data has not been overwritten.",15,colors[3]));return;}
  org.json.JSONArray entries=data.optJSONArray("entries");
  Runnable populate=()->{cards.removeAllViews();int count=0;if(entries!=null)for(int i=entries.length()-1;i>=0;i--){
   JSONObject e=entries.optJSONObject(i);if(e==null)continue;JSONObject p=e.optJSONObject("project");if(p==null)continue;long id=e.optLong("id");String n=p.optString("name");boolean deleted=e.optBoolean("deleted"),archived=e.optBoolean("archived"),fav=e.optBoolean("favorite");
   boolean show=filter.equals("Trash")?deleted:!deleted&&(filter.equals("Archived")?archived:!archived&&(!filter.equals("Favorites")||fav));
   if(!show||!n.toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT)))continue;count++;
   LinearLayout card=column();card.setBackground(bg(colors[1],14));LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.topMargin=dp(8);cards.addView(card,cp);
   card.addView(label((fav?"★  ":"")+n,20,colors[2]));card.addView(label(p.optInt("width")+" × "+p.optInt("height")+"  ·  "+p.optInt("fps_num")+"/"+p.optInt("fps_den")+" FPS  ·  Local",14,colors[3]));
   LinearLayout actions=new LinearLayout(this);card.addView(actions);if(deleted){actions.addView(action("Restore",true,()->mutate("restore",id,"")));}else{
   actions.addView(action("Open",true,()->{if(callProjects("open",id,"",0,0,0)!=null){selectedProject=id;workspace="Edit";render();}}));
   actions.addView(action("More",false,()->{String[] opts={"Rename","Duplicate",fav?"Unfavorite":"Favorite",archived?"Unarchive":"Archive","Move to trash"};new android.app.AlertDialog.Builder(this).setTitle(n).setItems(opts,(d,index)->{switch(index){case 0:nameDialog("Rename",n,v->mutate("rename",id,v));break;case 1:mutate("duplicate",id,"");break;case 2:mutate("favorite",id,"");break;case 3:mutate("archive",id,"");break;case 4:new android.app.AlertDialog.Builder(this).setMessage("Move project to trash? Original media is untouched.").setNegativeButton("Cancel",null).setPositiveButton("Move",(a,b)->mutate("delete",id,"")).show();break;}}).show();}));}
  }if(count==0)cards.addView(label("No projects here",16,colors[3]));};
  search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){query=s.toString();populate.run();}public void afterTextChanged(android.text.Editable s){}});populate.run();
 }
}
