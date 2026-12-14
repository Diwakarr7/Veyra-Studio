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
 private static native String nativeGpuSmoke();
 private static native String nativeCompositorSmoke();
 private static native void nativeGpuRelease();
 private static native void nativeGpuTrim();
 private static native String nativeBackup(String path,String mode,String input);
 private static final java.util.concurrent.ExecutorService GPU_EXEC=java.util.concurrent.Executors.newSingleThreadExecutor();
 private static final java.util.concurrent.atomic.AtomicBoolean GPU_BUSY=new java.util.concurrent.atomic.AtomicBoolean(false);
 private static native String nativeProjects(String path,String request);
 private static native String nativeTimeline(String path,long id,String request);
 private static native String nativeLayerPlan(String path,long id,long frame);
 private static native String nativeCompositeExportPlan(String path,long id,int width,int height,boolean videoOnly);
 private static native String nativeMedia(String path,long id,String mode,String input);
 private static final int MEDIA_PICK=4201;
 private static final int VIDEO_EXPORT_PICK=4307;
 private static final java.util.concurrent.ExecutorService EXPORT_IO=java.util.concurrent.Executors.newSingleThreadExecutor();
 private TimelineExport exporter;
 private java.util.concurrent.atomic.AtomicBoolean compositeExportCancel;
 private boolean exporting(){return exporter!=null||compositeExportCancel!=null||exportCopying;}
 private java.io.File pendingExport;
 private boolean exportCopying=false;
 private android.app.AlertDialog exportDialog;
 private static final java.util.concurrent.ExecutorService DECODE_EXEC=java.util.concurrent.Executors.newSingleThreadExecutor();
 private static final java.util.concurrent.atomic.AtomicBoolean DECODE_BUSY=new java.util.concurrent.atomic.AtomicBoolean(false);
 private java.util.concurrent.atomic.AtomicBoolean decodeCancel;
 private static final java.util.concurrent.ExecutorService MEDIA_EXEC=java.util.concurrent.Executors.newSingleThreadExecutor();
 private long mediaPickerProject=0;
 private long selectedProject=0; private String filter="All", query="";
 private SharedPreferences prefs;
 private String theme="Midnight",accent="Violet",workspace="Projects";
 private int scale=100; private boolean compact=false;
 private int[] colors; private LinearLayout root,body;
 private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
 @Override public void onCreate(Bundle state){super.onCreate(state);
  try{System.loadLibrary("veyra_android");prefs=getSharedPreferences("appearance",MODE_PRIVATE);
   JSONObject j=new JSONObject(prefs.getString("settings","{}"));theme=j.optString("theme","Midnight");accent=j.optString("accent","Violet");scale=j.optInt("scale",100);compact=j.optBoolean("compact",false);
   restoreSession(state);restoreExport(state);render();showUpdatedNotice();
  }catch(Exception|LinkageError e){TextView v=new TextView(this);v.setText("Veyra Studio: startup error");setContentView(v);}
 }
 @Override protected void onSaveInstanceState(Bundle out){out.putString("workspace",workspace);out.putLong("selectedProject",selectedProject);out.putLong("mediaPickerProject",mediaPickerProject);if(pendingExport!=null&&!exportCopying)out.putString("pendingExport",pendingExport.getAbsolutePath());super.onSaveInstanceState(out);}
 private void save(){prefs.edit().putString("settings",nativeSettings(theme,accent,scale,compact)).apply();render();}
 private GradientDrawable bg(int c,int radius){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(radius));return g;}
 private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
 private TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setTextSize(size*scale/100f);t.setPadding(dp(12),dp(compact?6:10),dp(12),dp(compact?6:10));return t;}
 private TextView action(String s,boolean active,Runnable r){TextView t=label(s,15,active?colors[4]:colors[2]);t.setBackground(bg(colors[1],12));t.setGravity(Gravity.CENTER_VERTICAL);t.setMinHeight(dp(48));t.setOnClickListener(v->r.run());t.setFocusable(true);return t;}
 private void restoreSession(Bundle state){
  SharedPreferences session=getSharedPreferences("session",MODE_PRIVATE);
  workspace=state!=null?state.getString("workspace","Projects"):session.getString("workspace","Projects");
  selectedProject=state!=null?state.getLong("selectedProject"):session.getLong("selectedProject",0);
  mediaPickerProject=state!=null?state.getLong("mediaPickerProject"):session.getLong("mediaPickerProject",0);
  if(!java.util.Arrays.asList(nativeWorkspaces().split("\\|")).contains(workspace))workspace="Projects";
  if(selectedProject!=0){
   try{
    JSONObject req=new JSONObject();req.put("action","open");req.put("id",selectedProject);
    JSONObject result=new JSONObject(nativeProjects(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),req.toString()));
    if(result.has("error")||result.optLong("selected",0)!=selectedProject){selectedProject=0;workspace="Projects";}
   }catch(Exception e){selectedProject=0;workspace="Projects";}
  }else if(!workspace.equals("Projects")&&!workspace.equals("Settings"))workspace="Projects";
 }
 private void persistSession(){
  getSharedPreferences("session",MODE_PRIVATE).edit().putLong("selectedProject",selectedProject).putString("workspace",workspace).putLong("mediaPickerProject",mediaPickerProject).apply();
 }
 private VulkanPreview livePreview;
 private boolean videoPlaying=false;
 private boolean experimentalNative(){return getSharedPreferences("decoder_policy",MODE_PRIVATE).getBoolean("native",false);}
 private AudioPreview audioPreview;
 private float audioGain=1f;
 private boolean audioMuted=false;
 private TextView audioStatus;
 private String audioSource;
 private AudioPreview audio(){if(audioPreview==null){audioPreview=new AudioPreview(this);audioPreview.gain(audioGain,audioMuted);}return audioPreview;}
 private void syncAudio(long p){
  if(liveComposition!=null){if(audioPreview!=null)audioPreview.pause();return;}
  if(!videoPlaying||p<0){if(audioPreview!=null)audioPreview.pause();return;}
  if(timelineMode&&activePlan!=null){for(int i=0;i<activePlan.length();i++){JSONObject seg=activePlan.optJSONObject(i);if(seg==null)continue;long start=seg.optLong("start_us"),end=seg.optLong("end_us");if(p>=start&&p<end){long in=seg.optLong("source_in_us"),out=seg.optLong("source_out_us");audio().sync(seg.optString("uri"),"timeline:"+i,Math.min(out-1,in+p-start),out);return;}}if(audioPreview!=null)audioPreview.pause();}
  else if(audioSource!=null&&playbackDurationUs>p)audio().sync(audioSource,"source:"+audioSource,p,playbackDurationUs);
 }
 private boolean timelineMode=false;
 private JSONObject liveComposition;
 private org.json.JSONArray activePlan;
 private PlaybackSession playbackSession;
 private boolean scrubbing=false;
 private boolean scrubWasPlaying=false;
 private long playbackPositionUs=0;
 private SeekBar playbackSeek;
 private TextView playbackTime;
 private long playbackDurationUs=0;
 private final android.os.Handler playbackUi=new android.os.Handler(android.os.Looper.getMainLooper());
 private String timeText(long us){long sec=Math.max(0,us)/1000000;return String.format(java.util.Locale.ROOT,"%02d:%02d",sec/60,sec%60);}
 private void updatePlaybackUi(){
  if(livePreview==null||playbackSeek==null)return;
  long p=livePreview.position();if(p>=0)playbackPositionUs=p;syncAudio(p);if(audioStatus!=null)audioStatus.setText(liveComposition!=null?"Composite preview · audio not mixed yet":audioPreview==null?"Audio idle":audioPreview.getStatus());
  if(!scrubbing)playbackTime.setText(timeText(playbackPositionUs)+" / "+timeText(playbackDurationUs)+(videoPlaying?" · Playing":" · Paused"));
  if(playbackDurationUs>0&&!scrubbing)playbackSeek.setProgress((int)Math.min(1000,Math.max(0,playbackPositionUs*1000.0/playbackDurationUs)));
 }
 private void stopPlayback(){
  if(audioPreview!=null)audioPreview.stop();audioSource=null;
  if(playbackSession!=null){playbackSession.close();playbackSession=null;previewRequest++;}
  if(videoPlaying&&decodeCancel!=null)decodeCancel.set(true);
  videoPlaying=false;if(livePreview!=null)livePreview.setPlaying(false);
  playbackUi.removeCallbacks(playbackTicker);updatePlaybackUi();
 }
 private void pausePlayback(){
  if(audioPreview!=null)audioPreview.pause();
  if(livePreview!=null)livePreview.holdPresentation(true);
  if(playbackSession!=null&&videoPlaying)playbackSession.pause();
  videoPlaying=false;if(livePreview!=null)livePreview.setPlaying(false);
  playbackUi.removeCallbacks(playbackTicker);updatePlaybackUi();
 }
 private void resumePlayback(String uri){
  if(playbackSession!=null&&uri.equals(playbackSession.uri)&&!playbackSession.cancel.get()){
   if(audioPreview!=null)audioPreview.resumeAlignment();if(livePreview!=null)livePreview.holdPresentation(false);playbackSession.resume();videoPlaying=true;if(livePreview!=null)livePreview.setPlaying(true);
   playbackUi.removeCallbacks(playbackTicker);playbackUi.post(playbackTicker);return;
  }
  startPlayback(uri,playbackDurationUs>0&&playbackPositionUs>=playbackDurationUs-100000?0:playbackPositionUs,true);
 }
 private final Runnable playbackTicker=new Runnable(){public void run(){updatePlaybackUi();if(videoPlaying)playbackUi.postDelayed(this,50);}};
 private void playbackControls(){
  playbackTime=label("00:00 / 00:00 · Paused",14,colors[3]);body.addView(playbackTime);
  playbackSeek=new SeekBar(this);playbackSeek.setMax(1000);body.addView(playbackSeek);
  playbackSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
   public void onProgressChanged(SeekBar bar,int progress,boolean user){if(user&&playbackDurationUs>0&&playbackTime!=null){long desired=(long)(playbackDurationUs*(progress/1000.0));playbackTime.setText(timeText(desired)+" / "+timeText(playbackDurationUs)+" · Seeking");}}
   public void onStartTrackingTouch(SeekBar bar){scrubWasPlaying=videoPlaying;pausePlayback();scrubbing=true;}
   public void onStopTrackingTouch(SeekBar bar){boolean resume=scrubWasPlaying;scrubbing=false;if(liveComposition!=null){long seek=(long)(playbackDurationUs*(bar.getProgress()/1000.0));startComposite(liveComposition,Math.min(seek,Math.max(0,playbackDurationUs-1)),resume);return;}if(timelineMode&&activePlan!=null){long seek=(long)(playbackDurationUs*(bar.getProgress()/1000.0));startTimeline(activePlan,Math.min(seek,Math.max(0,playbackDurationUs-1)),resume);return;}String uri=savedPreview(selectedProject);if(uri==null||playbackDurationUs<=0)return;long seek=(long)(playbackDurationUs*(bar.getProgress()/1000.0));startPlayback(uri,Math.min(seek,Math.max(0,playbackDurationUs-100000)),resume);}
  });
  LinearLayout row=new LinearLayout(this);row.addView(action("Play",true,()->{if(liveComposition!=null){if(!videoPlaying){if(playbackSession!=null&&!playbackSession.cancel.get()){if(audioPreview!=null)audioPreview.resumeAlignment();livePreview.holdPresentation(false);playbackSession.resume();videoPlaying=true;livePreview.setPlaying(true);playbackUi.post(playbackTicker);}else startComposite(liveComposition,playbackPositionUs>=playbackDurationUs-100000?0:playbackPositionUs,true);}return;}if(timelineMode&&activePlan!=null){if(!videoPlaying){if(playbackSession!=null&&!playbackSession.cancel.get()){if(audioPreview!=null)audioPreview.resumeAlignment();livePreview.holdPresentation(false);playbackSession.resume();videoPlaying=true;livePreview.setPlaying(true);playbackUi.post(playbackTicker);}else startTimeline(activePlan,playbackPositionUs>=playbackDurationUs-100000?0:playbackPositionUs,true);}return;}String uri=savedPreview(selectedProject);if(uri==null){Toast.makeText(this,"Select a video first",Toast.LENGTH_SHORT).show();return;}if(!videoPlaying)resumePlayback(uri);}),new LinearLayout.LayoutParams(0,-2,1));
  row.addView(action("Pause",false,this::pausePlayback),new LinearLayout.LayoutParams(0,-2,1));body.addView(row);
  Switch nativeDecoder=new Switch(this);nativeDecoder.setText("Experimental Rust NDK decoder (off = compatibility)");nativeDecoder.setTextColor(colors[2]);nativeDecoder.setChecked(experimentalNative());nativeDecoder.setOnCheckedChangeListener((b,on)->{stopPlayback();getSharedPreferences("decoder_policy",MODE_PRIVATE).edit().putBoolean("native",on).apply();Toast.makeText(this,"Decoder changed. Press Play to restart.",Toast.LENGTH_SHORT).show();});body.addView(nativeDecoder);
  audioStatus=label("Audio idle",13,colors[3]);body.addView(audioStatus);Switch mute=new Switch(this);mute.setText("Mute preview audio");mute.setTextColor(colors[2]);mute.setChecked(audioMuted);mute.setOnCheckedChangeListener((b,c)->{audioMuted=c;if(audioPreview!=null)audioPreview.gain(audioGain,audioMuted);});body.addView(mute);
  body.addView(label("Preview volume",13,colors[3]));SeekBar gain=new SeekBar(this);gain.setMax(100);gain.setProgress(Math.round(audioGain*100));body.addView(gain);gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int p,boolean u){audioGain=p/100f;if(audioPreview!=null)audioPreview.gain(audioGain,audioMuted);}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});
 }
 private void startPlayback(String uri,long seekUs,boolean play){
  timelineMode=false;activePlan=null;liveComposition=null;if(audioPreview!=null)audioPreview.stop();audioSource=uri;
  VulkanPreview target=livePreview;long id=selectedProject;if(target==null||id==0||!activityResumed)return;
  if(playbackSession!=null)playbackSession.close();
  if(decodeCancel!=null)decodeCancel.set(true);
  final long token=++previewRequest;final PlaybackSession session=new PlaybackSession(uri);final boolean useNative=experimentalNative();
  playbackSession=play?session:null;decodeCancel=session.cancel;
  videoPlaying=play;target.clearFrame();target.setPlaying(play);playbackPositionUs=seekUs;if(play&&playbackDurationUs>seekUs)audio().prepare(uri,"source:"+uri,seekUs,playbackDurationUs);playbackUi.removeCallbacks(playbackTicker);if(play)playbackUi.post(playbackTicker);
  DECODE_EXEC.execute(()->{
   if(session.cancel.get())return;
   DECODE_BUSY.set(true);
   try{
    try{
     if(useNative)NativeVideo.stream(getApplicationContext(),android.net.Uri.parse(uri),session,target,seekUs,play);
     else{target.setBackend("Kotlin MediaCodec compatibility");target.setDecoderDiagnostic("Compatibility decoder selected");VideoDecode.stream(getApplicationContext(),android.net.Uri.parse(uri),session.cancel,frame->session.offer(frame,target,play),seekUs,play);}
    }catch(java.util.concurrent.CancellationException e){throw e;}
    catch(Exception | UnsatisfiedLinkError e){
     if(!useNative)throw e;
     if(session.cancel.get())throw new java.util.concurrent.CancellationException();
     target.setBackend("MediaCodec fallback");
     target.setDecoderDiagnostic("Java fallback — "+e.getClass().getSimpleName()+": "+String.valueOf(e.getMessage()));
     session.resetTiming();
     long resume=target.position();
     long fallbackSeek=play&&resume>=seekUs?resume:seekUs;
     VideoDecode.stream(getApplicationContext(),android.net.Uri.parse(uri),session.cancel,frame->session.offer(frame,target,play),fallbackSeek,play);
    }
    session.drain(target);
   }catch(java.util.concurrent.CancellationException ignored){}
   catch(Exception|LinkageError e){target.setDecoderDiagnostic("Playback error: "+e.getMessage());runOnUiThread(()->{if(token==previewRequest&&!isDestroyed()&&!session.cancel.get())Toast.makeText(this,"Playback: "+e.getMessage(),Toast.LENGTH_LONG).show();});}
   finally{session.close();DECODE_BUSY.set(false);runOnUiThread(()->{if(token==previewRequest&&livePreview==target){playbackSession=null;videoPlaying=false;if(audioPreview!=null)audioPreview.stop();target.setPlaying(false);playbackUi.removeCallbacks(playbackTicker);updatePlaybackUi();}});}
  });
 }

 private boolean activityResumed=false;
 private long previewRequest=0;
 private String previewKey(long id){return "video."+id;}
 private SharedPreferences previewPrefs(){return getSharedPreferences("preview_selection",MODE_PRIVATE);}
 private String savedPreview(long id){return previewPrefs().getString(previewKey(id),null);}
 private void forgetPreview(long id){previewPrefs().edit().remove(previewKey(id)).apply();}
 private void clearPreview(){
  timelineMode=false;activePlan=null;liveComposition=null;
  stopPlayback();playbackPositionUs=0;playbackDurationUs=0;
  previewRequest++;if(decodeCancel!=null)decodeCancel.set(true);
  if(selectedProject!=0)forgetPreview(selectedProject);
  if(livePreview!=null)livePreview.clearFrame();
 }
 private void restorePreview(){
  if(timelineMode||!activityResumed||livePreview==null||selectedProject==0||!workspace.equals("Edit")||livePreview.hasFrame())return;
  final long id=selectedProject;String uri=savedPreview(id);if(uri==null)return;
  JSONObject data=callProjects("open",id,"",0,0,0);if(data==null)return;
  boolean found=false;org.json.JSONArray entries=data.optJSONArray("entries");
  if(entries!=null)for(int i=0;i<entries.length();i++){
   JSONObject e=entries.optJSONObject(i);if(e==null||e.optLong("id")!=id)continue;
   org.json.JSONArray media=e.optJSONArray("media");if(media!=null)for(int k=0;k<media.length();k++){
    JSONObject m=media.optJSONObject(k);if(m!=null&&uri.equals(m.optString("uri"))&&m.optString("mime").startsWith("video/")){found=true;playbackDurationUs=Math.max(0,m.optLong("duration_ms"))*1000L;break;}
   }break;
  }
  if(!found){forgetPreview(id);return;}
  requestPreview(uri,true);
 }
 private void render(){
  stopPlayback();timelineMode=false;activePlan=null;liveComposition=null;playbackSeek=null;playbackTime=null;audioStatus=null;playbackPositionUs=0;playbackDurationUs=0;
  previewRequest++;
  if(decodeCancel!=null)decodeCancel.set(true);
  persistSession();
  if(livePreview!=null){livePreview.dispose();livePreview=null;}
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
  if(workspace.equals("Settings"))settings();else if(workspace.equals("Projects")){projectsHub();}else{if(selectedProject!=0){body.addView(label("Active project #"+selectedProject,18,colors[2]));body.addView(action("Project settings",true,this::activeSettings));}if(workspace.equals("Edit")){TextView previewStatus=label("Initializing Vulkan preview…",15,colors[3]);body.addView(previewStatus);android.view.SurfaceView preview=new android.view.SurfaceView(this);body.addView(preview,new LinearLayout.LayoutParams(-1,dp(300)));livePreview=new VulkanPreview(preview,previewStatus);body.addView(action("Decoder diagnostics",false,()->{if(livePreview!=null)new android.app.AlertDialog.Builder(this).setTitle("Decoder diagnostics").setMessage(livePreview.performanceSummary()).setNeutralButton("Share report",(d,i)->shareDiagnostics(livePreview==null?"":livePreview.performanceSummary())).setPositiveButton("OK",null).show();}));playbackControls();body.addView(action("Show GPU test pattern",false,this::clearPreview));if(selectedProject!=0){timelinePanel();mediaLibrary();}restorePreview();}else{body.addView(label("Workspace reserved for "+workspace,18,colors[2]));body.addView(label("Editing engine integration is not available in this workspace.",15,colors[3]));}}
 }
 private void choice(String heading,String[] options,String current,java.util.function.Consumer<String> cb){body.addView(label(heading,17,colors[2]));LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);for(String item:options){TextView t=action(item,item.equals(current),()->cb.accept(item));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(4);row.addView(t,p);}body.addView(row);}
 private void settings(){body.addView(action("Run engine diagnostics",true,this::combinedDiagnostics));body.addView(action("Export project backup",true,()->backupPicker(true)));body.addView(action("Restore project backup",false,()->backupPicker(false)));body.addView(action("Check for updates",true,this::checkUpdates));body.addView(action("Vulkan GPU diagnostics",true,this::gpuDiagnostics));body.addView(action("GPU compositor pixel test",true,this::compositorDiagnostics));body.addView(action("Trim idle GPU textures",false,()->GPU_EXEC.execute(()->{nativeGpuTrim();runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"Idle textures released",Toast.LENGTH_SHORT).show();});})));body.addView(action("Release GPU resources",false,()->{GPU_EXEC.execute(()->{nativeGpuRelease();runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"GPU context released",Toast.LENGTH_SHORT).show();});});}));choice("Theme",new String[]{"Midnight","Amoled","Light"},theme,v->{theme=v;save();});choice("Accent",new String[]{"Violet","Blue","Teal","Rose"},accent,v->{accent=v;save();});choice("Interface scale",new String[]{"85","100","115","130"},Integer.toString(scale),v->{scale=Integer.parseInt(v);save();});Switch toggle=new Switch(this);toggle.setText("Compact spacing");toggle.setTextColor(colors[2]);toggle.setChecked(compact);toggle.setOnCheckedChangeListener((b,c)->{compact=c;save();});body.addView(toggle);body.addView(action("Reset appearance",false,()->{theme="Midnight";accent="Violet";scale=100;compact=false;save();}));}

 private JSONObject callProjects(String action,long id,String name,int w,int h,int fps){
  try{JSONObject req=new JSONObject();req.put("action",action);req.put("id",id);req.put("name",name);req.put("width",w);req.put("height",h);req.put("fps",fps);
  JSONObject result=new JSONObject(nativeProjects(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),req.toString()));
  if(result.has("error")){Toast.makeText(this,result.getString("error"),Toast.LENGTH_LONG).show();return null;}return result;
  }catch(Exception e){Toast.makeText(this,"Project operation failed",Toast.LENGTH_LONG).show();return null;}
 }
 private void mutate(String action,long id,String name){if(callProjects(action,id,name,0,0,0)!=null){if(action.equals("delete"))forgetPreview(id);if(action.equals("delete")&&selectedProject==id){selectedProject=0;workspace="Projects";}render();}}
 private void nameDialog(String title,String initial,java.util.function.Consumer<String> accept){EditText input=new EditText(this);input.setSingleLine(true);input.setText(initial);new android.app.AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->accept.accept(input.getText().toString())).show();}
 private void createProject(){compositionDialog(0,null);}
 private EditText numberField(LinearLayout form,String title,int value){
  TextView caption=new TextView(this);caption.setText(title);form.addView(caption);
  EditText field=new EditText(this);field.setSingleLine(true);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setText(Integer.toString(value));form.addView(field);return field;
 }
 private void compositionDialog(long id,JSONObject p){
  boolean creating=id==0;
  LinearLayout form=column();form.setPadding(dp(20),dp(8),dp(20),dp(8));
  EditText name=new EditText(this);name.setSingleLine(true);name.setHint("Project name");name.setText(creating?"Untitled Project":p.optString("name"));if(creating)form.addView(name);
  TextView presetTitle=new TextView(this);presetTitle.setText("Resolution / aspect ratio presets");form.addView(presetTitle);
  Spinner preset=new Spinner(this);String[] sizes={"Custom / current","1920 × 1080 (16:9)","1080 × 1920 (9:16)","3840 × 2160 (16:9)","2160 × 3840 (9:16)","1080 × 1080 (1:1)","2560 × 1440 (16:9)","1440 × 1080 (4:3)","2520 × 1080 (21:9)"};int[][] dims={{0,0},{1920,1080},{1080,1920},{3840,2160},{2160,3840},{1080,1080},{2560,1440},{1440,1080},{2520,1080}};
  ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,sizes);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);preset.setAdapter(adapter);form.addView(preset);
  EditText width=numberField(form,"Width (pixels)",creating?1920:p.optInt("width"));EditText height=numberField(form,"Height (pixels)",creating?1080:p.optInt("height"));EditText fps=numberField(form,"Frame rate (FPS, 1–120)",creating?30:p.optInt("fps_num"));
  preset.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onNothingSelected(android.widget.AdapterView<?> parent){}public void onItemSelected(android.widget.AdapterView<?> parent,View v,int position,long item){if(position>0){width.setText(Integer.toString(dims[position][0]));height.setText(Integer.toString(dims[position][1]));}}});
  ScrollView scroll=new ScrollView(this);scroll.addView(form);android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle(creating?"New project":"Project settings").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton(creating?"Create":"Save",null).create();
  dialog.setOnShowListener(d->dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{int w=Integer.parseInt(width.getText().toString()),h=Integer.parseInt(height.getText().toString()),f=Integer.parseInt(fps.getText().toString());if(w<1||w>7680||h<1||h>7680||f<1||f>120){Toast.makeText(this,"Dimensions 1–7680; FPS 1–120",Toast.LENGTH_LONG).show();return;}if(callProjects(creating?"create":"settings",id,name.getText().toString(),w,h,f)!=null){dialog.dismiss();render();}}catch(NumberFormatException ex){Toast.makeText(this,"Enter valid width, height and FPS",Toast.LENGTH_LONG).show();}}));dialog.show();
 }
 private void activeSettings(){JSONObject data=callProjects("open",selectedProject,"",0,0,0);if(data==null)return;org.json.JSONArray entries=data.optJSONArray("entries");if(entries==null)return;for(int i=0;i<entries.length();i++){JSONObject e=entries.optJSONObject(i);if(e!=null&&e.optLong("id")==selectedProject){JSONObject p=e.optJSONObject("project");if(p!=null)compositionDialog(selectedProject,p);return;}}}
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
   card.addView(label((fav?"★  ":"")+n,20,colors[2]));card.addView(label(p.optInt("width")+" × "+p.optInt("height")+"  ·  "+(p.optInt("fps_den")==1?Integer.toString(p.optInt("fps_num")):p.optInt("fps_num")+"/"+p.optInt("fps_den"))+" FPS  ·  Local",14,colors[3]));
   LinearLayout actions=new LinearLayout(this);card.addView(actions);if(deleted){actions.addView(action("Restore",true,()->mutate("restore",id,"")));}else{
   actions.addView(action("Open",true,()->{if(callProjects("open",id,"",0,0,0)!=null){selectedProject=id;workspace="Edit";render();}}));
   actions.addView(action("More",false,()->{String[] opts={"Rename","Duplicate",fav?"Unfavorite":"Favorite",archived?"Unarchive":"Archive","Move to trash","Project settings"};new android.app.AlertDialog.Builder(this).setTitle(n).setItems(opts,(d,index)->{switch(index){case 0:nameDialog("Rename",n,v->mutate("rename",id,v));break;case 1:mutate("duplicate",id,"");break;case 2:mutate("favorite",id,"");break;case 3:mutate("archive",id,"");break;case 4:new android.app.AlertDialog.Builder(this).setMessage("Move project to trash? Original media is untouched.").setNegativeButton("Cancel",null).setPositiveButton("Move",(a,b)->mutate("delete",id,"")).show();break;case 5:compositionDialog(id,p);break;}}).show();}));}
  }if(count==0)cards.addView(label("No projects here",16,colors[3]));};
  search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){query=s.toString();populate.run();}public void afterTextChanged(android.text.Editable s){}});populate.run();
 }

 private void shareDiagnostics(String details){
  String report=details;try{report=EngineDiagnostics.hardware(this).toString(2)+"\n\n"+details;}catch(Exception ignored){}
  android.content.Intent i=new android.content.Intent(android.content.Intent.ACTION_SEND);i.setType("text/plain");i.putExtra(android.content.Intent.EXTRA_TEXT,report);startActivity(android.content.Intent.createChooser(i,"Share diagnostics"));
 }
 private void combinedDiagnostics(){
  if(!GPU_BUSY.compareAndSet(false,true)){Toast.makeText(this,"GPU test already running",Toast.LENGTH_SHORT).show();return;}
  final android.app.ProgressDialog progress=new android.app.ProgressDialog(this);progress.setMessage("Running engine and hardware checks…");progress.setCancelable(false);progress.show();
  GPU_EXEC.execute(()->{
   String report;try{report="Core: "+nativeCoreStatus()+"\n\n"+EngineDiagnostics.hardware(getApplicationContext()).toString(2)+"\n\nVulkan: "+EngineDiagnostics.gpuSummary(nativeGpuSmoke()).toString(2);}catch(Exception|LinkageError e){report="Diagnostics failed: "+e.getMessage();}finally{GPU_BUSY.set(false);}
   final String output=report;runOnUiThread(()->{if(isDestroyed()||isFinishing())return;progress.dismiss();new android.app.AlertDialog.Builder(this).setTitle("Engine diagnostics").setMessage(output).setNeutralButton("Share",(d,i)->{android.content.Intent share=new android.content.Intent(android.content.Intent.ACTION_SEND);share.setType("text/plain");share.putExtra(android.content.Intent.EXTRA_TEXT,output);startActivity(android.content.Intent.createChooser(share,"Share diagnostics"));}).setPositiveButton("OK",null).show();});
  });
 }
 private void compositorDiagnostics(){
  if(!GPU_BUSY.compareAndSet(false,true)){Toast.makeText(this,"GPU test already running",Toast.LENGTH_SHORT).show();return;}
  final android.app.ProgressDialog progress=new android.app.ProgressDialog(this);progress.setMessage("Checking layer transforms and blending…");progress.setCancelable(false);progress.show();
  GPU_EXEC.execute(()->{String output;try{output=new JSONObject(nativeCompositorSmoke()).toString(2);}catch(Exception|LinkageError e){output="Compositor test failed: "+e.getMessage();}finally{GPU_BUSY.set(false);}final String report=output;runOnUiThread(()->{if(isDestroyed()||isFinishing())return;progress.dismiss();new android.app.AlertDialog.Builder(this).setTitle("GPU compositor diagnostic").setMessage(report).setPositiveButton("OK",null).show();});});
 }
 private void gpuDiagnostics(){
  if(!GPU_BUSY.compareAndSet(false,true)){Toast.makeText(this,"GPU test already running",Toast.LENGTH_SHORT).show();return;}
  LinearLayout target=body;TextView status=label("Running Vulkan render and pixel verification…",15,colors[2]);target.addView(status);
  GPU_EXEC.execute(()->{String result;try{result=nativeGpuSmoke();}catch(Exception|LinkageError e){result="{\"error\":\"Native GPU test failed\"}";}finally{GPU_BUSY.set(false);}final String output=result;
   runOnUiThread(()->{if(isFinishing()||isDestroyed()||body!=target)return;try{JSONObject r=new JSONObject(output);if(r.has("error")){status.setText("GPU test failed: "+r.getString("error"));return;}if(!r.optBoolean("verified")){status.setText("GPU output was not verified");return;}
    status.setText("Vulkan pixel test passed\nGPU: "+r.optString("adapter")+"\nDriver: "+r.optString("driver")+"\nDevice type: "+r.optString("device_type")+"\nMax texture dimension: "+r.optInt("max_texture_dimension")+"\nContext generation: "+r.optLong("context_generation")+"\nFrames rendered: "+r.optLong("frames_rendered")+"\nRender + readback: "+String.format(java.util.Locale.ROOT,"%.2f ms",r.optDouble("render_readback_ms"))+"\nPool hits / misses: "+r.optLong("pool_hits")+" / "+r.optLong("pool_misses")+"\nPool evictions: "+r.optLong("pool_evictions")+"\nEstimated texture bytes: "+r.optLong("pool_bytes")+" / "+r.optLong("pool_budget")+"\nPeak texture bytes: "+r.optLong("pool_peak")+"\nCached textures: "+r.optInt("pool_count"));
    int w=r.getInt("width"),h=r.getInt("height");if(w!=256||h!=128)throw new IllegalStateException("Unexpected preview size");org.json.JSONArray a=r.getJSONArray("pixels");if(a.length()!=w*h)throw new IllegalStateException("Invalid preview");int[] pixels=new int[w*h];for(int i=0;i<pixels.length;i++)pixels[i]=(int)a.getLong(i);
    android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(pixels,w,h,android.graphics.Bitmap.Config.ARGB_8888);ImageView image=new ImageView(this);image.setImageBitmap(b);image.setAdjustViewBounds(true);image.setScaleType(ImageView.ScaleType.FIT_CENTER);target.addView(image,new LinearLayout.LayoutParams(-1,dp(180)));
   }catch(Exception e){status.setText("GPU result could not be displayed: "+e.getMessage());}});
  });
 }

 private boolean updateBusy=false;
 private void checkUpdates(){
  if(updateBusy)return;updateBusy=true;
  LinearLayout target=body;TextView status=label("Checking GitHub Releases…",15,colors[2]);target.addView(status);
  final long installed;try{android.content.pm.PackageInfo p=getPackageManager().getPackageInfo(getPackageName(),0);installed=android.os.Build.VERSION.SDK_INT>=28?p.getLongVersionCode():p.versionCode;}catch(Exception e){updateBusy=false;status.setText("Cannot read installed version");return;}
  new Thread(()->{
   String message;String download=null;long available=0;
   java.net.HttpURLConnection conn=null;
   try{
    conn=(java.net.HttpURLConnection)new java.net.URL("https://api.github.com/repos/Diwakarr7/Veyra-Studio/releases/latest").openConnection();
    conn.setConnectTimeout(10000);conn.setReadTimeout(10000);conn.setRequestProperty("Accept","application/vnd.github+json");
    int code=conn.getResponseCode();
    if(code==404){message="No published update yet. Installed build: "+installed;}
    else if(code!=200){message="Update check unavailable (HTTP "+code+").";}
    else{
     java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
     try(java.io.InputStream in=conn.getInputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(bytes.size()+n>1048576)throw new java.io.IOException("Response too large");bytes.write(buf,0,n);}}
     JSONObject release=new JSONObject(bytes.toString("UTF-8"));String tag=release.optString("tag_name");
     if(!tag.matches("build-[0-9]{1,10}"))throw new java.io.IOException("Invalid release version");
     long latest=Long.parseLong(tag.substring(6));available=latest;
     if(latest<=installed){message="You are up to date. Installed build: "+installed;}
     else{
      String expected="https://github.com/Diwakarr7/Veyra-Studio/releases/download/"+tag+"/veyra-studio-arm64.apk";
      org.json.JSONArray assets=release.optJSONArray("assets");
      if(assets!=null)for(int i=0;i<assets.length();i++){JSONObject a=assets.optJSONObject(i);if(a!=null&&expected.equals(a.optString("browser_download_url"))){download=expected;break;}}
      message=download==null?"New release found, but no compatible APK asset.":"Update available: build "+latest+" (installed "+installed+"). Android checks the APK signature before installation.";
     }
    }
   }catch(Exception e){message="Update check failed. Check your internet connection and try again.";}finally{if(conn!=null)conn.disconnect();}
   final String text=message,url=download;final long version=available;runOnUiThread(()->{updateBusy=false;if(isFinishing()||isDestroyed()||body!=target)return;status.setText(text);if(url!=null)new android.app.AlertDialog.Builder(this).setTitle("Update available").setMessage(text+"\n\nDownload and install inside Veyra Studio?").setNegativeButton("Later",null).setPositiveButton("Update",(dialog,which)->downloadUpdate(url,version)).show();else new android.app.AlertDialog.Builder(this).setTitle("Software update").setMessage(text).setPositiveButton("OK",null).show();});
  },"veyra-update-check").start();
 }

 private void downloadUpdate(String url,long version){
  if(updateBusy)return;
  if(!getPackageManager().canRequestPackageInstalls()){
   new android.app.AlertDialog.Builder(this).setTitle("Allow app updates").setMessage("Android requires permission to install updates from Veyra Studio. Enable it, return here, then check for updates again.").setNegativeButton("Cancel",null).setPositiveButton("Open settings",(d,w)->startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+getPackageName())))).show();return;
  }
  updateBusy=true;
  android.app.ProgressDialog progress=new android.app.ProgressDialog(this);progress.setTitle("Downloading update");progress.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);progress.setMax(100);progress.setIndeterminate(true);progress.setCancelable(false);progress.show();
  new Thread(()->{
   java.io.File file=null;java.net.HttpURLConnection conn=null;int sessionId=-1;
   android.content.pm.PackageInstaller installer=getPackageManager().getPackageInstaller();
   try{
    file=java.io.File.createTempFile("veyra-update-",".apk",getCacheDir());
    conn=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();conn.setConnectTimeout(15000);conn.setReadTimeout(30000);
    if(conn.getResponseCode()!=200)throw new java.io.IOException("Download HTTP "+conn.getResponseCode());
    long total=conn.getContentLengthLong(),limit=512L*1024*1024;if(total>limit)throw new java.io.IOException("Update too large");
    long done=0;int previous=-1;
    try(java.io.InputStream in=conn.getInputStream();java.io.FileOutputStream out=new java.io.FileOutputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){done+=n;if(done>limit)throw new java.io.IOException("Update too large");out.write(b,0,n);if(total>0){int percent=(int)(100*done/total);if(percent!=previous){previous=percent;final int p=percent;runOnUiThread(()->{if(!isDestroyed()){progress.setIndeterminate(false);progress.setProgress(p);}});}}}out.getFD().sync();}
    if(total>0&&done!=total)throw new java.io.IOException("Incomplete download");
    android.content.pm.PackageManager pm=getPackageManager();
    int flag=android.os.Build.VERSION.SDK_INT>=28?android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES:android.content.pm.PackageManager.GET_SIGNATURES;
    android.content.pm.PackageInfo candidate=pm.getPackageArchiveInfo(file.getAbsolutePath(),flag),current=pm.getPackageInfo(getPackageName(),flag);
    if(candidate==null||!getPackageName().equals(candidate.packageName))throw new java.io.IOException("Unexpected APK package");
    long cv=android.os.Build.VERSION.SDK_INT>=28?candidate.getLongVersionCode():candidate.versionCode;
    long iv=android.os.Build.VERSION.SDK_INT>=28?current.getLongVersionCode():current.versionCode;
    if(cv!=version||cv<=iv)throw new java.io.IOException("Unexpected update version");
    android.content.pm.Signature[] a=android.os.Build.VERSION.SDK_INT>=28?candidate.signingInfo.getApkContentsSigners():candidate.signatures;
    android.content.pm.Signature[] b=android.os.Build.VERSION.SDK_INT>=28?current.signingInfo.getApkContentsSigners():current.signatures;
    if(a==null||b==null||a.length==0||!new java.util.HashSet<>(java.util.Arrays.asList(a)).equals(new java.util.HashSet<>(java.util.Arrays.asList(b))))throw new java.io.IOException("Signing key differs. Existing projects are safe. Do not uninstall.");
    android.content.pm.PackageInstaller.SessionParams params=new android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);params.setAppPackageName(getPackageName());params.setSize(file.length());
    sessionId=installer.createSession(params);
    try(android.content.pm.PackageInstaller.Session session=installer.openSession(sessionId);java.io.InputStream in=new java.io.FileInputStream(file);java.io.OutputStream out=session.openWrite("base.apk",0,file.length())){byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);session.fsync(out);}
    android.content.Intent callback=new android.content.Intent(this,UpdateReceiver.class);callback.setAction("studio.veyra.app.UPDATE_RESULT");
    int flags=android.app.PendingIntent.FLAG_UPDATE_CURRENT;if(android.os.Build.VERSION.SDK_INT>=31)flags|=android.app.PendingIntent.FLAG_MUTABLE;
    android.app.PendingIntent pending=android.app.PendingIntent.getBroadcast(this,sessionId,callback,flags);
    getSharedPreferences("updates",MODE_PRIVATE).edit().putLong("pending_version",version).commit();
    try(android.content.pm.PackageInstaller.Session session=installer.openSession(sessionId)){session.commit(pending.getIntentSender());}sessionId=-1;
    runOnUiThread(()->{updateBusy=false;if(!isDestroyed()){progress.dismiss();Toast.makeText(this,"Confirm installation in Android. Reopen Veyra when finished.",Toast.LENGTH_LONG).show();}});
   }catch(Exception e){if(sessionId>=0)try{installer.abandonSession(sessionId);}catch(Exception ignored){}getSharedPreferences("updates",MODE_PRIVATE).edit().remove("pending_version").apply();final String reason=e.getMessage();runOnUiThread(()->{updateBusy=false;if(!isDestroyed()){progress.dismiss();new android.app.AlertDialog.Builder(this).setTitle("Update not installed").setMessage(reason).setPositiveButton("OK",null).show();}});}
   finally{if(conn!=null)conn.disconnect();if(file!=null)file.delete();}
  },"veyra-update-download").start();
 }
 private void showUpdatedNotice(){
  android.content.SharedPreferences p=getSharedPreferences("updates",MODE_PRIVATE);long pending=p.getLong("pending_version",0);if(pending==0)return;
  try{android.content.pm.PackageInfo i=getPackageManager().getPackageInfo(getPackageName(),0);long code=android.os.Build.VERSION.SDK_INT>=28?i.getLongVersionCode():i.versionCode;if(code>=pending){p.edit().remove("pending_version").apply();new android.app.AlertDialog.Builder(this).setTitle("Update installed").setMessage("Veyra Studio has restarted on build "+code+". Your local projects are preserved.").setPositiveButton("OK",null).show();}}catch(Exception ignored){}
 }

 private static final int BACKUP_EXPORT=4101,BACKUP_IMPORT=4102;
 private void backupPicker(boolean export){
  android.content.Intent intent=new android.content.Intent(export?android.content.Intent.ACTION_CREATE_DOCUMENT:android.content.Intent.ACTION_OPEN_DOCUMENT);
  intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);intent.setType(export?"application/json":"*/*");
  if(export)intent.putExtra(android.content.Intent.EXTRA_TITLE,"Veyra-projects-"+System.currentTimeMillis()+".json");
  try{startActivityForResult(intent,export?BACKUP_EXPORT:BACKUP_IMPORT);}catch(Exception e){Toast.makeText(this,"File picker unavailable",Toast.LENGTH_LONG).show();}
 }
 private JSONObject backupCall(String mode,String input)throws Exception{
  JSONObject r=new JSONObject(nativeBackup(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),mode,input));
  if(r.has("error"))throw new java.io.IOException(r.getString("error"));return r;
 }
 @Override protected void onActivityResult(int request,int result,android.content.Intent data){
  super.onActivityResult(request,result,data);
  if(request==VIDEO_EXPORT_PICK){if(result==RESULT_OK&&data!=null&&data.getData()!=null)saveExport(data.getData());else if(pendingExport!=null)Toast.makeText(this,"Export retained temporarily; use Save last export",Toast.LENGTH_LONG).show();return;}
  if(request==MEDIA_PICK){if(result==RESULT_OK&&data!=null)importPickedMedia(data,mediaPickerProject);mediaPickerProject=0;persistSession();return;}
  if((request!=BACKUP_EXPORT&&request!=BACKUP_IMPORT)||result!=RESULT_OK||data==null||data.getData()==null)return;
  android.net.Uri uri=data.getData();
  if(request==BACKUP_IMPORT){new android.app.AlertDialog.Builder(this).setTitle("Restore project backup").setMessage("Import copies of all projects, including archived and trashed projects. Existing projects will not be overwritten. Repeated imports create copies.").setNegativeButton("Cancel",null).setPositiveButton("Restore",(d,w)->performBackup(request,uri)).show();}else performBackup(request,uri);
 }
 private void performBackup(int request,android.net.Uri uri){
  try{
   if(request==BACKUP_EXPORT){
    JSONObject r=backupCall("export","");byte[] bytes=r.getString("backup").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    if(bytes.length>16*1024*1024)throw new java.io.IOException("Backup exceeds 16 MB");
    try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new java.io.IOException("Cannot open destination");out.write(bytes);out.flush();}
    Toast.makeText(this,"Exported "+r.getInt("count")+" projects. Keep this file outside the app.",Toast.LENGTH_LONG).show();
   }else{
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
    try(java.io.InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new java.io.IOException("Cannot open backup");byte[] buf=new byte[8192];int count;while((count=in.read(buf))!=-1){if(bytes.size()+count>16*1024*1024)throw new java.io.IOException("Backup exceeds 16 MB");bytes.write(buf,0,count);}}
    JSONObject r=backupCall("import",bytes.toString("UTF-8"));render();Toast.makeText(this,"Restored "+r.getInt("count")+" projects",Toast.LENGTH_LONG).show();
   }
  }catch(Exception e){new android.app.AlertDialog.Builder(this).setTitle("Backup operation failed").setMessage(e.getMessage()).setPositiveButton("OK",null).show();}
 }

 @Override public void onTrimMemory(int level){super.onTrimMemory(level);if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)GPU_EXEC.execute(()->nativeGpuRelease());else GPU_EXEC.execute(()->nativeGpuTrim());}

 @Override protected void onPause(){stopPlayback();activityResumed=false;previewRequest++;if(decodeCancel!=null)decodeCancel.set(true);persistSession();if(livePreview!=null)livePreview.pause();super.onPause();}
 @Override protected void onResume(){super.onResume();activityResumed=true;if(livePreview!=null)livePreview.resume();restorePreview();}
 @Override protected void onDestroy(){cancelExport();if(!isChangingConfigurations()&&!exportCopying&&pendingExport!=null){pendingExport.delete();pendingExport=null;}stopPlayback();activityResumed=false;previewRequest++;if(decodeCancel!=null)decodeCancel.set(true);if(livePreview!=null){livePreview.dispose();livePreview=null;}super.onDestroy();}

 private JSONObject mediaCall(long id,String mode,String raw)throws Exception{
  JSONObject result=new JSONObject(nativeMedia(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),id,mode,raw));
  if(result.has("error"))throw new java.io.IOException(result.getString("error"));return result;
 }
 private void pickMedia(){
  if(selectedProject==0)return;mediaPickerProject=selectedProject;persistSession();
  android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
  intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);intent.setType("*/*");
  intent.putExtra(android.content.Intent.EXTRA_MIME_TYPES,new String[]{"video/*","audio/*","image/*"});
  intent.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,true);
  intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION|android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
  try{startActivityForResult(intent,MEDIA_PICK);}catch(Exception e){mediaPickerProject=0;persistSession();Toast.makeText(this,"File picker unavailable",Toast.LENGTH_LONG).show();}
 }
 private void importPickedMedia(android.content.Intent data,long id){
  if(id==0)return;
  java.util.LinkedHashSet<android.net.Uri> uris=new java.util.LinkedHashSet<>();
  if(data.getData()!=null)uris.add(data.getData());
  android.content.ClipData clips=data.getClipData();if(clips!=null)for(int i=0;i<clips.getItemCount();i++){android.net.Uri u=clips.getItemAt(i).getUri();if(u!=null)uris.add(u);}
  if(uris.size()>100){Toast.makeText(this,"Select up to 100 files at once",Toast.LENGTH_LONG).show();return;}
  Toast.makeText(this,"Reading media metadata…",Toast.LENGTH_SHORT).show();
  MEDIA_EXEC.execute(()->{
   org.json.JSONArray items=new org.json.JSONArray();java.util.ArrayList<String> errors=new java.util.ArrayList<>();
   for(android.net.Uri uri:uris){try{
    getContentResolver().takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
    items.put(MediaProbe.read(getApplicationContext(),uri));
   }catch(Exception e){errors.add(uri.getLastPathSegment()+": "+e.getClass().getSimpleName());}}
   runOnUiThread(()->{
    // Commit on the UI thread alongside all other catalog writes, even if picker activity is being replaced.
    try{int added=items.length()==0?0:mediaCall(id,"import",items.toString()).optInt("added");
     if(!isDestroyed()&&!isFinishing()){
      if(selectedProject==id&&workspace.equals("Edit"))render();
      Toast.makeText(this,added+" added, "+(items.length()-added)+" refreshed, "+errors.size()+" failed",Toast.LENGTH_LONG).show();
      if(!errors.isEmpty())new android.app.AlertDialog.Builder(this).setTitle("Some files could not be imported").setMessage(android.text.TextUtils.join("\n",errors)).setPositiveButton("OK",null).show();
     }
    }catch(Exception e){if(!isDestroyed())Toast.makeText(this,"Media save failed: "+e.getMessage(),Toast.LENGTH_LONG).show();}
   });
  });
 }

 private JSONObject timelineCall(JSONObject req){
  try{JSONObject result=new JSONObject(nativeTimeline(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),selectedProject,req.toString()));if(result.has("error"))throw new IllegalArgumentException(result.optString("error"));return result;}
  catch(Exception e){Toast.makeText(this,String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();return null;}
 }
 private JSONObject command(String action,Object... pairs){
  JSONObject j=new JSONObject();try{j.put("action",action);for(int i=0;i<pairs.length;i+=2)j.put((String)pairs[i],pairs[i+1]);}catch(org.json.JSONException e){throw new IllegalArgumentException(e);}return j;
 }
 private void editTimeline(JSONObject req){stopPlayback();if(timelineCall(req)!=null)render();}
 private void appendToTrack(String uri){
  JSONObject data=timelineCall(command("list"));if(data==null)return;
  org.json.JSONArray tracks=data.optJSONObject("project").optJSONArray("tracks");if(tracks==null||tracks.length()==0){Toast.makeText(this,"Add a track first",Toast.LENGTH_SHORT).show();return;}
  String[] names=new String[tracks.length()];for(int i=0;i<names.length;i++)names[i]=tracks.optJSONObject(i).optString("name");
  new android.app.AlertDialog.Builder(this).setTitle("Append to track").setItems(names,(d,i)->editTimeline(command("append","track",i,"uri",uri))).show();
 }
 private String mediaName(String uri,JSONObject catalog){org.json.JSONArray es=catalog==null?null:catalog.optJSONArray("entries");if(es!=null)for(int i=0;i<es.length();i++){JSONObject e=es.optJSONObject(i);if(e==null||e.optLong("id")!=selectedProject)continue;org.json.JSONArray ms=e.optJSONArray("media");if(ms!=null)for(int k=0;k<ms.length();k++){JSONObject m=ms.optJSONObject(k);if(m!=null&&uri.equals(m.optString("uri")))return m.optString("name","Clip");}}return "Clip";}

 private void restoreExport(Bundle state){
  if(state==null)return;String path=state.getString("pendingExport");if(path==null)return;
  try{java.io.File f=new java.io.File(path).getCanonicalFile(),dir=new java.io.File(getCacheDir(),"exports").getCanonicalFile();if(dir.equals(f.getParentFile())&&f.getName().startsWith("veyra-")&&f.getName().endsWith(".mp4")&&f.isFile()&&f.length()>0)pendingExport=f;}catch(java.io.IOException ignored){}
 }
 private void exportOptions(org.json.JSONArray plan,JSONObject project){
  if(exporting()){Toast.makeText(this,"An export is already running",Toast.LENGTH_SHORT).show();return;}
  LinearLayout form=column();form.setPadding(dp(12),dp(8),dp(12),dp(8));
  int w=project.optInt("width",1920),h=project.optInt("height",1080);
  form.addView(label("MP4 · H.264 video / AAC audio",16,colors[2]));
  form.addView(label("Source frame cadence; project FPS conversion is not applied yet.",13,colors[3]));
  EditText width=numberField(form,"Output width (even pixels)",w),height=numberField(form,"Output height (even pixels)",h);
  CheckBox audio=new CheckBox(this);audio.setText("Include original clip audio");audio.setChecked(true);form.addView(audio);
  form.addView(label("Fit video within output size; black bars may appear. Device codec support determines available export formats.",13,colors[3]));
  android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("Export timeline").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Render MP4",null).create();
  dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{try{int a=Integer.parseInt(width.getText().toString()),b=Integer.parseInt(height.getText().toString());if(a<2||b<2||a>3840||b>3840||a%2!=0||b%2!=0||(long)a*b>8294400L)throw new NumberFormatException();dialog.dismiss();beginExport(plan,a,b,audio.isChecked());}catch(NumberFormatException e){Toast.makeText(this,"Use even dimensions up to 4K UHD pixels",Toast.LENGTH_LONG).show();}}));dialog.show();
 }
 private void cancelExport(){
  if(compositeExportCancel!=null)compositeExportCancel.set(true);
  TimelineExport e=exporter;exporter=null;if(e!=null)try{e.cancel();}catch(Exception ignored){}
  if(exportDialog!=null){exportDialog.dismiss();exportDialog=null;}
 }
 private void beginExport(org.json.JSONArray plan,int width,int height,boolean audio){
  if(exporting())return;
  stopPlayback();previewRequest++;if(decodeCancel!=null)decodeCancel.set(true);
  if(pendingExport!=null){pendingExport.delete();pendingExport=null;}
  exportDialog=new android.app.AlertDialog.Builder(this).setTitle("Rendering timeline").setMessage("Preparing MP4… Keep Veyra open.").setNegativeButton("Cancel",(d,w)->cancelExport()).create();
  exportDialog.setCancelable(false);exportDialog.show();
  // Wait for the serialized preview worker to release its decoder before opening export codecs.
  TimelineExport e=new TimelineExport(this);exporter=e;
  DECODE_EXEC.execute(()->runOnUiThread(()->{
   if(exporter!=e||isDestroyed()||isFinishing())return;
   e.start(plan,width,height,audio,new TimelineExport.Callback(){
    public void progress(int percent){if(exporter==e&&exportDialog!=null)exportDialog.setMessage("Rendering MP4 · "+percent+"%");}
    public void completed(java.io.File file){if(exporter!=e||isDestroyed()){file.delete();return;}exporter=null;if(exportDialog!=null){exportDialog.dismiss();exportDialog=null;}pendingExport=file;pickExportDestination();}
    public void failed(String message){if(exporter!=e||isDestroyed())return;exporter=null;if(exportDialog!=null){exportDialog.dismiss();exportDialog=null;}new android.app.AlertDialog.Builder(MainActivity.this).setTitle("Export failed").setMessage(message).setPositiveButton("OK",null).show();}
   });
  }));
 }
 private void compositeExportOptions(JSONObject project){
  if(exporting())return;
  LinearLayout form=column();int w=project.optInt("width",1920),h=project.optInt("height",1080);double scale=Math.min(1.0,Math.min(1920.0/w,Math.min(1920.0/h,Math.sqrt(2073600.0/((double)w*h)))));
  EditText width=numberField(form,"Output width",Math.max(2,((int)(w*scale)/2)*2)),height=numberField(form,"Output height",Math.max(2,((int)(h*scale)/2)*2));
  form.addView(label("Experimental H.264 video-only export. No sound. Two overlapping 1080p sources, up to 10 minutes. Requires flexible YUV encoder support.",13,colors[3]));
  new android.app.AlertDialog.Builder(this).setTitle("Export composition without audio").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Render silent MP4",(d,b)->{
   try{int a=Integer.parseInt(width.getText().toString()),z=Integer.parseInt(height.getText().toString());JSONObject plan=new JSONObject(nativeCompositeExportPlan(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),selectedProject,a,z,true));if(plan.has("error"))throw new IllegalArgumentException(plan.getString("error"));beginCompositeExport(plan);}catch(Exception e){Toast.makeText(this,String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
  }).show();
 }
 private void beginCompositeExport(JSONObject plan){
  if(exporting())return;if(pendingExport!=null){Toast.makeText(this,"Save the previous export first",Toast.LENGTH_LONG).show();return;}
  stopPlayback();previewRequest++;if(decodeCancel!=null)decodeCancel.set(true);
  final java.util.concurrent.atomic.AtomicBoolean token=new java.util.concurrent.atomic.AtomicBoolean(false);compositeExportCancel=token;
  exportDialog=new android.app.AlertDialog.Builder(this).setTitle("Rendering composition").setMessage("Preparing silent MP4… Keep Veyra open.").setNegativeButton("Cancel",(d,w)->cancelExport()).create();exportDialog.setCancelable(false);exportDialog.show();
  DECODE_EXEC.execute(()->{
   java.io.File result=null;String error=null;final int[] last={-1};
   try{if(!token.get())result=CompositeExport.render(getApplicationContext(),plan,token,percent->{if(percent!=last[0]){last[0]=percent;runOnUiThread(()->{if(compositeExportCancel==token&&exportDialog!=null)exportDialog.setMessage("Rendering composition · "+percent+"%");});}});}catch(java.util.concurrent.CancellationException ignored){}catch(Exception|LinkageError e){error=String.valueOf(e.getMessage());}
   final java.io.File file=result;final String failure=error;
   runOnUiThread(()->{if(compositeExportCancel!=token||isDestroyed()||isFinishing()){if(file!=null)file.delete();return;}compositeExportCancel=null;if(exportDialog!=null){exportDialog.dismiss();exportDialog=null;}if(token.get()){if(file!=null)file.delete();return;}if(file!=null){pendingExport=file;pickExportDestination();}else new android.app.AlertDialog.Builder(this).setTitle("Composition export failed").setMessage(failure==null?"No output":failure).setPositiveButton("OK",null).show();});
  });
 }
 private void pickExportDestination(){
  if(pendingExport==null||!pendingExport.isFile()||exportCopying)return;
  android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT);
  intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);intent.setType("video/mp4");intent.putExtra(android.content.Intent.EXTRA_TITLE,"Veyra-"+System.currentTimeMillis()+".mp4");
  try{startActivityForResult(intent,VIDEO_EXPORT_PICK);}catch(Exception e){Toast.makeText(this,"Cannot open save picker",Toast.LENGTH_LONG).show();}
 }
 private void saveExport(android.net.Uri destination){
  final java.io.File file=pendingExport;if(file==null||!file.isFile()||exportCopying){Toast.makeText(this,"No completed export",Toast.LENGTH_LONG).show();return;}
  exportCopying=true;
  android.app.AlertDialog saving=new android.app.AlertDialog.Builder(this).setTitle("Saving MP4").setMessage("Copying completed video to selected destination…").setCancelable(false).create();saving.show();
  EXPORT_IO.execute(()->{
   String error=null;
   try(java.io.InputStream in=new java.io.FileInputStream(file);java.io.OutputStream out=getContentResolver().openOutputStream(destination,"wt")){
    if(out==null)throw new java.io.IOException("Cannot open destination");byte[] buf=new byte[256*1024];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);out.flush();
   }catch(Exception e){error=String.valueOf(e.getMessage());}
   final String failure=error;if(failure==null)file.delete();
   runOnUiThread(()->{exportCopying=false;if(failure==null)pendingExport=null;if(isDestroyed()||isFinishing())return;saving.dismiss();
    if(failure==null){Toast.makeText(this,"MP4 saved successfully",Toast.LENGTH_LONG).show();render();}
    else{new android.app.AlertDialog.Builder(this).setTitle("Save failed").setMessage(failure+"\nThe private rendered file is retained. The selected destination may contain a partial copy.").setNegativeButton("Close",null).setPositiveButton("Retry",(d,w)->pickExportDestination()).show();render();}
   });
  });
 }


 private void transformDialog(JSONObject clip){
  JSONObject style=clip.optJSONObject("style");
  final String[] keys={"x","y","scale_x","scale_y","rotation_deg","opacity"};
  final String[] captions={"Center X (0–1)","Center Y (0–1)","Scale X (1 = fit)","Scale Y (1 = fit)","Clockwise rotation (degrees)","Opacity (0–1)"};
  final double[] defaults={0.5,0.5,1,1,0,1};
  LinearLayout form=column();EditText[] fields=new EditText[keys.length];
  for(int i=0;i<keys.length;i++){form.addView(label(captions[i],14,colors[2]));fields[i]=new EditText(this);fields[i].setSingleLine(true);fields[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);fields[i].setText(Double.toString(style==null?defaults[i]:style.optDouble(keys[i],defaults[i])));form.addView(fields[i]);}
  Spinner blend=new Spinner(this);blend.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"Normal","Add"}));blend.setSelection(style!=null&&"add".equals(style.optString("blend"))?1:0);form.addView(blend);
  ScrollView scroll=new ScrollView(this);scroll.addView(form);
  android.app.AlertDialog d=new android.app.AlertDialog.Builder(this).setTitle("Layer transform").setView(scroll).setNegativeButton("Cancel",null).setNeutralButton("Reset",(x,w)->editTimeline(command("set_style","id",clip.optLong("id"),"style",commandStyle(defaults,"normal")))).setPositiveButton("Apply",null).create();
  d.setOnShowListener(x->d.getButton(-1).setOnClickListener(v->{try{double[] vals=new double[keys.length];for(int i=0;i<vals.length;i++){vals[i]=Double.parseDouble(fields[i].getText().toString());if(!Double.isFinite(vals[i]))throw new NumberFormatException();}
   if(Math.abs(vals[0])>8||Math.abs(vals[1])>8||vals[2]<0.001||vals[2]>16||vals[3]<0.001||vals[3]>16||Math.abs(vals[4])>36000||vals[5]<0||vals[5]>1)throw new NumberFormatException();
   JSONObject cmd=command("set_style","id",clip.optLong("id"),"style",commandStyle(vals,blend.getSelectedItemPosition()==1?"add":"normal"));stopPlayback();if(timelineCall(cmd)!=null){d.dismiss();render();}
  }catch(NumberFormatException e){Toast.makeText(this,"Invalid transform values",Toast.LENGTH_SHORT).show();}}));d.show();
 }
 private JSONObject commandStyle(double[] v,String blend){
  JSONObject s=new JSONObject();try{s.put("x",v[0]);s.put("y",v[1]);s.put("scale_x",v[2]);s.put("scale_y",v[3]);s.put("rotation_deg",v[4]);s.put("opacity",v[5]);s.put("blend",blend);}catch(org.json.JSONException e){throw new IllegalArgumentException(e);}return s;
 }
 private void previewComposite(long frame){
  if(exporting())return;
  final JSONObject plan;try{plan=new JSONObject(nativeLayerPlan(new java.io.File(getFilesDir(),"projects.json").getAbsolutePath(),selectedProject,frame));if(plan.has("error"))throw new IllegalArgumentException(plan.getString("error"));}catch(Exception e){Toast.makeText(this,String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();return;}
  stopPlayback();if(decodeCancel!=null)decodeCancel.set(true);final long token=++previewRequest;
  final java.util.concurrent.atomic.AtomicBoolean cancel=new java.util.concurrent.atomic.AtomicBoolean(false);decodeCancel=cancel;
  android.app.AlertDialog progress=new android.app.AlertDialog.Builder(this).setTitle("Rendering composition frame "+frame).setMessage("Decoding bounded preview frames and compositing on Vulkan…").setNegativeButton("Cancel",(d,w)->cancel.set(true)).create();
  progress.setOnCancelListener(d->cancel.set(true));progress.show();
  DECODE_EXEC.execute(()->{android.graphics.Bitmap image=null;String error=null;
   try{if(!cancel.get())image=LayerPreview.render(getApplicationContext(),plan,cancel);}
   catch(java.util.concurrent.CancellationException ignored){}catch(Exception|LinkageError e){error=String.valueOf(e.getMessage());}
   final android.graphics.Bitmap result=image;final String failure=error;
   runOnUiThread(()->{if(isDestroyed()||isFinishing()||token!=previewRequest||cancel.get()){if(result!=null)result.recycle();if(!isDestroyed()&&!isFinishing())progress.dismiss();return;}progress.dismiss();
    if(result==null){new android.app.AlertDialog.Builder(this).setTitle("Composition preview failed").setMessage(failure==null?"No frame":failure).setPositiveButton("OK",null).show();return;}
    LinearLayout layout=column();layout.addView(label("Approximate still preview · video layers only · "+plan.optJSONArray("layers").length()+" layers",13,colors[3]));ImageView view=new ImageView(this);view.setImageBitmap(result);view.setAdjustViewBounds(true);view.setScaleType(ImageView.ScaleType.FIT_CENTER);layout.addView(view,new LinearLayout.LayoutParams(-1,dp(360)));
    android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("Composition · frame "+frame).setView(layout).setPositiveButton("Close",null).create();dialog.setOnDismissListener(d->{view.setImageDrawable(null);result.recycle();});dialog.show();
   });
  });
 }

 private void timelinePanel(){
  JSONObject data=timelineCall(command("list"));if(data==null)return;JSONObject project=data.optJSONObject("project");if(project==null)return;
  org.json.JSONArray tracks=project.optJSONArray("tracks");if(tracks==null)return;
  JSONObject catalog=callProjects("open",selectedProject,"",0,0,0);
  body.addView(label("Timeline · "+data.optLong("duration_frames")+" frames",20,colors[2]));
  LinearLayout tools=new LinearLayout(this);HorizontalScrollView hs=new HorizontalScrollView(this);hs.addView(tools);body.addView(hs);
  tools.addView(action("+ Track",true,()->nameDialog("Track name","Track "+(tracks.length()+1),name->editTimeline(command("add_track","name",name)))));
  if(data.optBoolean("can_undo"))tools.addView(action("Undo",true,()->editTimeline(command("undo"))));
  if(data.optBoolean("can_redo"))tools.addView(action("Redo",true,()->editTimeline(command("redo"))));
  org.json.JSONArray plan=data.optJSONArray("preview_plan");
  if(plan!=null&&plan.length()>0){tools.addView(action("Play timeline",true,()->startTimeline(plan,0,true)));tools.addView(action("Export MP4",true,()->exportOptions(plan,project)));}
  else body.addView(label("Timeline playback: "+data.optString("preview_error","unavailable"),13,colors[3]));
  JSONObject live=data.optJSONObject("live_plan");if(live!=null){tools.addView(action("Play composition (silent)",true,()->startComposite(live,0,true)));tools.addView(action("Export composition (silent)",true,()->compositeExportOptions(project)));}else if(data.optLong("duration_frames")>0)body.addView(label("Live composition: "+data.optString("live_error","unavailable"),13,colors[3]));
  if(data.optLong("duration_frames")>0)tools.addView(action("Composite frame",true,()->timelineNumbers("Preview composition frame",new String[]{"Frame (0–"+(data.optLong("duration_frames")-1)+")"},new long[]{0},v->previewComposite(v[0]))));
  if(pendingExport!=null&&!exportCopying)tools.addView(action("Save last export",false,this::pickExportDestination));
  for(int ti=0;ti<tracks.length();ti++){
   JSONObject track=tracks.optJSONObject(ti);if(track==null)continue;final int trackIndex=ti;
   body.addView(label(track.optString("name"),15,colors[2]));LinearLayout clips=new LinearLayout(this);HorizontalScrollView scroll=new HorizontalScrollView(this);scroll.addView(clips);body.addView(scroll);
   org.json.JSONArray arr=track.optJSONArray("clips");if(arr==null||arr.length()==0){clips.addView(label("Empty track",13,colors[3]));continue;}
   for(int ci=0;ci<arr.length();ci++){JSONObject c=arr.optJSONObject(ci);if(c==null)continue;final int index=ci;
    long len=c.optLong("duration");String name=mediaName(c.optString("media"),catalog);
    TextView tile=action(name+" · "+len+"f\n"+c.optLong("start")+" → "+(c.optLong("start")+len),true,()->clipMenu(c,trackIndex,index,arr,tracks.length()));
    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp((int)Math.min(260,Math.max(110,len/2))),-2);lp.setMargins(dp(2),dp(2),dp(2),dp(2));clips.addView(tile,lp);
   }
  }
 }
 private void timelineNumbers(String title,String[] names,long[] initial,java.util.function.Consumer<long[]> accept){
  LinearLayout form=column();EditText[] fields=new EditText[names.length];for(int i=0;i<names.length;i++){form.addView(label(names[i],14,colors[2]));fields[i]=new EditText(this);fields[i].setInputType(android.text.InputType.TYPE_CLASS_NUMBER);fields[i].setText(Long.toString(initial[i]));form.addView(fields[i]);}
  android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle(title).setView(form).setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create();
  dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{try{long[] values=new long[fields.length];for(int i=0;i<values.length;i++){values[i]=Long.parseLong(fields[i].getText().toString());if(values[i]<0)throw new NumberFormatException();}dialog.dismiss();accept.accept(values);}catch(NumberFormatException e){Toast.makeText(this,"Enter non-negative frame numbers",Toast.LENGTH_SHORT).show();}}));dialog.show();
 }
 private void clipMenu(JSONObject c,int track,int index,org.json.JSONArray clips,int trackCount){
  long id=c.optLong("id"),start=c.optLong("start"),len=c.optLong("duration");
  String[] options={"Trim source range","Split at timeline frame","Move to track / frame","Reorder on track (compact)","Merge with next","Remove clip","Transform / opacity"};
  new android.app.AlertDialog.Builder(this).setTitle("Clip #"+id).setItems(options,(d,i)->{
   switch(i){
    case 0:timelineNumbers("Trim",new String[]{"Source in (frames)","Duration (frames)"},new long[]{c.optLong("source_in"),len},v->editTimeline(command("trim","id",id,"source_in",v[0],"duration",v[1])));break;
    case 1:timelineNumbers("Split",new String[]{"Timeline frame"},new long[]{start+len/2},v->editTimeline(command("split","id",id,"at",v[0])));break;
    case 2:timelineNumbers("Move",new String[]{"Track number (1–"+trackCount+")","Start frame"},new long[]{track+1,start},v->{if(v[0]<1||v[0]>trackCount){Toast.makeText(this,"Invalid track",Toast.LENGTH_SHORT).show();return;}editTimeline(command("move","id",id,"track",v[0]-1,"start",v[1]));});break;
    case 3:timelineNumbers("Reorder",new String[]{"Clip position (1–"+clips.length()+")"},new long[]{index+1},v->{if(v[0]<1||v[0]>clips.length()){Toast.makeText(this,"Invalid position",Toast.LENGTH_SHORT).show();return;}editTimeline(command("reorder","id",id,"index",v[0]-1));});break;
    case 4:JSONObject next=clips.optJSONObject(index+1);if(next!=null)editTimeline(command("merge","left",id,"right",next.optLong("id")));else Toast.makeText(this,"No next clip",Toast.LENGTH_SHORT).show();break;
    case 5:new android.app.AlertDialog.Builder(this).setTitle("Remove clip?").setMessage("Original media remains unchanged.").setNegativeButton("Cancel",null).setPositiveButton("Remove",(x,w)->editTimeline(command("remove","id",id))).show();break;
    case 6:transformDialog(c);break;
   }
  }).show();
 }
 private void startComposite(JSONObject plan,long seek,boolean play){
  VulkanPreview target=livePreview;if(target==null||!activityResumed||exporting())return;
  stopPlayback();if(decodeCancel!=null)decodeCancel.set(true);
  final long token=++previewRequest;final PlaybackSession session=new PlaybackSession("composition");
  liveComposition=plan;timelineMode=true;activePlan=null;playbackDurationUs=plan.optLong("duration_us");playbackPositionUs=seek;
  playbackSession=play?session:null;decodeCancel=session.cancel;videoPlaying=play;target.clearFrame();target.setPlaying(play);
  target.setBackend("Android MediaCodec + Vulkan layers");target.setDecoderDiagnostic("Experimental live composition · two 1080p sources · silent · bounded decoder lookahead");
  playbackUi.removeCallbacks(playbackTicker);if(play)playbackUi.post(playbackTicker);else updatePlaybackUi();
  DECODE_EXEC.execute(()->{
   if(session.cancel.get())return;DECODE_BUSY.set(true);
   try{CompositePlayback.stream(getApplicationContext(),plan,seek,play,session,target);}
   catch(java.util.concurrent.CancellationException ignored){}
   catch(Exception|LinkageError e){runOnUiThread(()->{if(token==previewRequest&&!isDestroyed()&&!session.cancel.get())Toast.makeText(this,"Composition: "+e.getMessage(),Toast.LENGTH_LONG).show();});}
   finally{session.close();DECODE_BUSY.set(false);runOnUiThread(()->{if(token==previewRequest&&livePreview==target){playbackSession=null;videoPlaying=false;target.setPlaying(false);playbackUi.removeCallbacks(playbackTicker);updatePlaybackUi();}});}
  });
 }
 private void startTimeline(org.json.JSONArray plan,long seek,boolean play){
  VulkanPreview target=livePreview;if(target==null||!activityResumed||plan.length()==0)return;
  stopPlayback();if(decodeCancel!=null)decodeCancel.set(true);
  final long token=++previewRequest;final PlaybackSession session=new PlaybackSession("timeline");final boolean useNative=experimentalNative();
  timelineMode=true;activePlan=plan;liveComposition=null;playbackDurationUs=plan.optJSONObject(plan.length()-1).optLong("end_us");playbackPositionUs=seek;
  playbackSession=play?session:null;decodeCancel=session.cancel;videoPlaying=play;target.setPlaying(play);target.clearFrame();target.setPlaying(play);
  if(play){for(int i=0;i<plan.length();i++){JSONObject seg=plan.optJSONObject(i);if(seg==null)continue;long start=seg.optLong("start_us"),end=seg.optLong("end_us");if(seek>=start&&seek<end){long out=seg.optLong("source_out_us");audio().prepare(seg.optString("uri"),"timeline:"+i,Math.min(out-1,seg.optLong("source_in_us")+seek-start),out);break;}}}
  playbackUi.removeCallbacks(playbackTicker);if(play)playbackUi.post(playbackTicker);
  DECODE_EXEC.execute(()->{
   if(session.cancel.get())return;DECODE_BUSY.set(true);
   try{
    for(int i=0;i<plan.length();i++){
     JSONObject seg=plan.getJSONObject(i);long start=seg.getLong("start_us"),end=seg.getLong("end_us"),in=seg.getLong("source_in_us"),out=seg.getLong("source_out_us");
     if(seek>=end)continue;if(session.cancel.get())throw new java.util.concurrent.CancellationException();
     long source=Math.min(out-1,in+Math.max(0,seek-start));android.net.Uri uri=android.net.Uri.parse(seg.getString("uri"));session.setRange(in,out,start,end);
     try{if(useNative)NativeVideo.stream(getApplicationContext(),uri,session,target,source,play);else{target.setBackend("Kotlin MediaCodec compatibility");target.setDecoderDiagnostic("Timeline compatibility decoder selected");VideoDecode.stream(getApplicationContext(),uri,session.cancel,f->session.offer(f,target,play),source,play);}}
     catch(PlaybackSession.RangeEnd done){}
     catch(java.util.concurrent.CancellationException e){throw e;}
     catch(Exception|UnsatisfiedLinkError e){
      if(!useNative)throw e;
      if(session.cancel.get())throw new java.util.concurrent.CancellationException();if(target.failed())throw new IllegalStateException("Preview surface unavailable",e);
      target.setBackend("MediaCodec fallback");target.setDecoderDiagnostic("Timeline MediaCodec fallback — "+e.getMessage());
      long last=session.lastSource();long resume=Math.max(source,last<0?source:last+1);
      if(resume<out)try{VideoDecode.stream(getApplicationContext(),uri,session.cancel,f->session.offer(f,target,play),resume,play);}catch(PlaybackSession.RangeEnd done){}
     }
     session.drain(target);if(!play)break;
    }
   }catch(java.util.concurrent.CancellationException ignored){}
   catch(Exception|LinkageError e){target.setDecoderDiagnostic("Timeline error: "+e.getMessage());runOnUiThread(()->{if(token==previewRequest&&!isDestroyed()&&!session.cancel.get())Toast.makeText(this,"Timeline: "+e.getMessage(),Toast.LENGTH_LONG).show();});}
   finally{session.close();DECODE_BUSY.set(false);runOnUiThread(()->{if(token==previewRequest&&livePreview==target){playbackSession=null;videoPlaying=false;if(audioPreview!=null)audioPreview.stop();target.setPlaying(false);playbackUi.removeCallbacks(playbackTicker);updatePlaybackUi();}});}
  });
 }

 private void mediaLibrary(){
  final long id=selectedProject;
  body.addView(label("Project media",20,colors[2]));body.addView(action("+ Import media",true,this::pickMedia));
  JSONObject data=callProjects("open",id,"",0,0,0);if(data==null)return;
  org.json.JSONArray entries=data.optJSONArray("entries"),media=null;
  if(entries!=null)for(int i=0;i<entries.length();i++){JSONObject e=entries.optJSONObject(i);if(e!=null&&e.optLong("id")==id){media=e.optJSONArray("media");break;}}
  if(media==null||media.length()==0){body.addView(label("No imported media",14,colors[3]));return;}
  for(int i=0;i<media.length();i++){
   JSONObject m=media.optJSONObject(i);if(m==null)continue;String uri=m.optString("uri"),name=m.optString("name");
   LinearLayout card=column();card.setBackground(bg(colors[1],10));body.addView(card);
   card.addView(label(name,16,colors[2]));String details=m.optString("mime");
   if(m.has("width")&&!m.isNull("width"))details+=" · "+m.optInt("width")+" × "+m.optInt("height");
   if(!m.isNull("duration_ms"))details+=" · "+String.format(java.util.Locale.ROOT,"%.3f s",m.optLong("duration_ms")/1000.0);
   if(!m.isNull("fps"))details+=" · "+m.optDouble("fps")+" FPS (metadata)";
   if(!m.isNull("rotation"))details+=" · "+m.optInt("rotation")+"°";
   if(!m.isNull("size_bytes"))details+=" · "+android.text.format.Formatter.formatFileSize(this,m.optLong("size_bytes"));
   if(!m.isNull("video_codec"))details+="\n"+m.optString("video_codec");
   if(!m.isNull("audio_codec"))details+=" · "+m.optString("audio_codec");
   if(!m.isNull("sample_rate"))details+=" · "+m.optInt("sample_rate")+" Hz";
   if(!m.isNull("channels"))details+=" · "+m.optInt("channels")+" ch";
   card.addView(label(details,13,colors[3]));TextView status=label("Checking source…",13,colors[3]);card.addView(status);
   MEDIA_EXEC.execute(()->{boolean ok=MediaProbe.accessible(getApplicationContext(),uri);runOnUiThread(()->{if(!isDestroyed()&&status.isAttachedToWindow())status.setText(ok?"Source available":"Missing or inaccessible source — import again");});});
   if(m.optString("mime").startsWith("video/")){card.addView(action("Preview video frame",true,()->{playbackDurationUs=Math.max(0,m.optLong("duration_ms"))*1000L;previewVideo(uri);}));card.addView(action("Test video decoder",true,()->testDecoder(uri,name)));}
   if(m.optString("mime").startsWith("video/")||m.optString("mime").startsWith("audio/"))card.addView(action("+ Add to timeline",true,()->appendToTrack(uri)));
   card.addView(action("Remove from project",false,()->new android.app.AlertDialog.Builder(this).setTitle("Remove media?").setMessage("The original file will not be deleted.").setNegativeButton("Cancel",null).setPositiveButton("Remove",(d,w)->{try{mediaCall(id,"remove",uri);if(uri.equals(savedPreview(id)))forgetPreview(id);render();}catch(Exception e){Toast.makeText(this,e.getMessage(),Toast.LENGTH_LONG).show();}}).show()));
  }
 }

 private void testDecoder(String uri,String name){
  if(playbackSession!=null||videoPlaying){stopPlayback();Toast.makeText(this,"Playback stopped; tap decoder test again",Toast.LENGTH_SHORT).show();return;}
  if(!DECODE_BUSY.compareAndSet(false,true)){Toast.makeText(this,"A decoder test is already running",Toast.LENGTH_SHORT).show();return;}
  final java.util.concurrent.atomic.AtomicBoolean cancel=new java.util.concurrent.atomic.AtomicBoolean(false);decodeCancel=cancel;
  android.app.AlertDialog progress=new android.app.AlertDialog.Builder(this).setTitle("Decoding "+name).setMessage("Testing up to 30 video frames. No source changes.").setNegativeButton("Cancel",(d,w)->cancel.set(true)).create();
  progress.setOnCancelListener(d->cancel.set(true));progress.show();
  DECODE_EXEC.execute(()->{
   String message;boolean passed=false;
   try{
    JSONObject result=VideoDecode.run(getApplicationContext(),android.net.Uri.parse(uri),cancel);
    message=result.optString("decoder")+"\n"+result.optString("classification")+"\n"+result.optString("mime")+"\nDecoded frames: "+result.optInt("frames")+"\nOutput: "+result.optInt("width")+" × "+result.optInt("height")+" (YUV 4:2:0)\nFirst / last PTS (µs): "+result.optLong("first_pts_us")+" / "+result.optLong("last_pts_us")+"\nSample checksum: "+result.optLong("sample_checksum")+"\nDecode time: "+String.format(java.util.Locale.ROOT,"%.1f ms",result.optDouble("elapsed_ms"))+"\nFallback attempts: "+result.optInt("fallback_attempts");passed=true;
   }catch(Exception e){message=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
   finally{DECODE_BUSY.set(false);}
   final String text=message;final boolean success=passed;
   runOnUiThread(()->{if(isDestroyed()||isFinishing())return;progress.dismiss();if(cancel.get())return;
    new android.app.AlertDialog.Builder(this).setTitle(success?"Video decode passed":"Video decode failed").setMessage(text).setPositiveButton("OK",null).show();
   });
  });
 }

 private void previewVideo(String uri){stopPlayback();timelineMode=false;activePlan=null;liveComposition=null;playbackPositionUs=0;requestPreview(uri,false);}
 private void requestPreview(String uri,boolean restoring){
  final VulkanPreview target=livePreview;final long id=selectedProject;
  if(target==null||id==0||!activityResumed)return;
  final long token=++previewRequest;
  if(!restoring){
   // Store the requested selection immediately, so a pause during decoding can restore it.
   previewPrefs().edit().putString(previewKey(id),uri).apply();
  }
  if(decodeCancel!=null)decodeCancel.set(true);
  final java.util.concurrent.atomic.AtomicBoolean cancel=new java.util.concurrent.atomic.AtomicBoolean(false);decodeCancel=cancel;
  if(!restoring)Toast.makeText(this,"Decoding first video frame…",Toast.LENGTH_SHORT).show();
  // Same single-thread executor as diagnostics. Stale requests exit before opening a codec.
  DECODE_EXEC.execute(()->{
   if(cancel.get())return;
   if(!DECODE_BUSY.compareAndSet(false,true)){runOnUiThread(()->{if(token==previewRequest&&!isDestroyed())Toast.makeText(this,"Decoder busy — select video again",Toast.LENGTH_SHORT).show();});return;}
   try{
    if(cancel.get())return;
    if(!MediaProbe.accessible(getApplicationContext(),uri))throw new java.io.IOException("Source missing or inaccessible");
    final VideoFrame[] frame=new VideoFrame[1];
    JSONObject result=VideoDecode.run(getApplicationContext(),android.net.Uri.parse(uri),cancel,f->frame[0]=f);
    runOnUiThread(()->{
     if(isDestroyed()||!activityResumed||cancel.get()||token!=previewRequest||livePreview!=target||selectedProject!=id||frame[0]==null)return;
     target.showFrame(frame[0]);playbackPositionUs=frame[0].pts;updatePlaybackUi();
     if(!restoring)Toast.makeText(this,result.optString("classification")+" · "+result.optString("decoder"),Toast.LENGTH_LONG).show();
    });
   }catch(Exception e){runOnUiThread(()->{
    if(isDestroyed()||!activityResumed||cancel.get()||token!=previewRequest||livePreview!=target||selectedProject!=id)return;
    target.clearFrame();
    Toast.makeText(this,"Preview unavailable: "+e.getMessage()+" — select media to retry",Toast.LENGTH_LONG).show();
   });}
   finally{DECODE_BUSY.set(false);}
  });
 }
}
