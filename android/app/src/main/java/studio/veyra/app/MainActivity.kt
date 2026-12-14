package studio.veyra.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.SurfaceView
import android.widget.*
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CancellationException
import kotlin.math.sqrt
import kotlin.math.abs

/** Android view shell; editing, media and export state belong to their Kotlin controllers and Rust core. */
class MainActivity : Activity() {
    private external fun nativePalette(json:String):IntArray?
    private external fun nativeSettings(theme:String,accent:String,scale:Int,compact:Boolean):String
    private external fun nativeWorkspaces():String
    companion object {
        private const val MEDIA_PICK=4201
        private const val BACKUP_EXPORT=4101
        private const val BACKUP_IMPORT=4102
    }
    private var mediaPickerProject=0L
    private var selectedProject=0L
    private var filter="All"
    private var query=""
    private lateinit var prefs:SharedPreferences
    private var theme="Midnight"
    private var accent="Violet"
    private var workspace="Projects"
    private var scale=100
    private var compact=false
    private var colors=IntArray(5)
    private lateinit var root:LinearLayout
    private lateinit var body:LinearLayout
    private var initialized=false
    private val store by lazy { ProjectStore(this) }
    private val diagnostics by lazy { DiagnosticsController(this) }
    private val updates by lazy { AppUpdates(this) }
    private val playback:PlaybackController by lazy { PlaybackController(this,{selectedProject},{workspace=="Edit"},{exports.busy()},store) }
    private val exports:ExportController by lazy { ExportController(this,PlaybackController.WORKER,{playback.invalidate()},{render()}) }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).let{Math.round(it)}
    private fun toast(s:String,long:Boolean=false){Toast.makeText(this,s,if(long)Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()}
    private fun bg(c:Int,radius:Int)=GradientDrawable().apply{setColor(c);cornerRadius=dp(radius).toFloat()}
    private fun column()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun label(s:String,size:Int,color:Int)=TextView(this).apply{text=s;setTextColor(color);textSize=size*scale/100f;setPadding(dp(12),dp(if(compact)6 else 10),dp(12),dp(if(compact)6 else 10))}
    private fun action(s:String,active:Boolean,r:()->Unit)=label(s,15,if(active)colors[4] else colors[2]).apply{
        background=bg(colors[1],12);gravity=Gravity.CENTER_VERTICAL;minHeight=dp(48);setOnClickListener{r()};isFocusable=true
    }
    private fun alive()=!isDestroyed&&!isFinishing
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        try{
            System.loadLibrary("veyra_android")
            prefs=getSharedPreferences("appearance",MODE_PRIVATE)
            val j=JSONObject(prefs.getString("settings","{}")?:"{}")
            theme=j.optString("theme","Midnight");accent=j.optString("accent","Violet");scale=j.optInt("scale",100);compact=j.optBoolean("compact",false)
            restoreSession(state);exports.restore(state);initialized=true;render();updates.showUpdatedNotice()
        }catch(e:Exception){startupError()}catch(e:LinkageError){startupError()}
    }
    private fun startupError(){initialized=false;setContentView(TextView(this).apply{text="Veyra Studio: startup error"})}
    override fun onSaveInstanceState(out:Bundle){
        out.putString("workspace",workspace);out.putLong("selectedProject",selectedProject);out.putLong("mediaPickerProject",mediaPickerProject)
        if(initialized)exports.saveState(out)
        super.onSaveInstanceState(out)
    }
    private fun save(){prefs.edit().putString("settings",nativeSettings(theme,accent,scale,compact)).apply();render()}
    private fun restoreSession(state:Bundle?){
        val session=getSharedPreferences("session",MODE_PRIVATE)
        workspace=(if(state!=null)state.getString("workspace","Projects") else session.getString("workspace","Projects"))?:"Projects"
        selectedProject=state?.getLong("selectedProject")?:session.getLong("selectedProject",0)
        mediaPickerProject=state?.getLong("mediaPickerProject")?:session.getLong("mediaPickerProject",0)
        if(workspace !in nativeWorkspaces().split('|'))workspace="Projects"
        if(selectedProject!=0L){
            try{
                val result=store.projects(command("open","id",selectedProject))
                if(result.optLong("selected",0)!=selectedProject){selectedProject=0;workspace="Projects"}
            }catch(_:Exception){selectedProject=0;workspace="Projects"}
        }else if(workspace!="Projects"&&workspace!="Settings")workspace="Projects"
    }
    private fun persistSession(){getSharedPreferences("session",MODE_PRIVATE).edit().putLong("selectedProject",selectedProject).putString("workspace",workspace).putLong("mediaPickerProject",mediaPickerProject).apply()}
    private fun playbackControls(){
        val time=label("00:00 / 00:00 · Paused",14,colors[3]);body.addView(time)
        val seek=SeekBar(this).apply{max=1000};body.addView(seek)
        seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(bar:SeekBar,progress:Int,user:Boolean){if(user)playback.scrubChanged(progress)}
            override fun onStartTrackingTouch(bar:SeekBar){playback.scrubStart()}
            override fun onStopTrackingTouch(bar:SeekBar){playback.scrubEnd(bar.progress)}
        })
        val row=LinearLayout(this);row.addView(action("Play",true){playback.play()},LinearLayout.LayoutParams(0,-2,1f));row.addView(action("Pause",false){playback.pause()},LinearLayout.LayoutParams(0,-2,1f));body.addView(row)
        body.addView(Switch(this).apply{text="Experimental Rust NDK decoder (off = compatibility)";setTextColor(colors[2]);isChecked=playback.experimentalNative();setOnCheckedChangeListener{_,on->playback.setExperimentalNative(on)}})
        val audioStatus=label("Audio idle",13,colors[3]);body.addView(audioStatus)
        body.addView(Switch(this).apply{text="Mute preview audio";setTextColor(colors[2]);isChecked=playback.isMuted();setOnCheckedChangeListener{_,on->playback.setMuted(on)}})
        body.addView(label("Preview volume",13,colors[3]))
        val gain=SeekBar(this).apply{max=100;progress=playback.volumePercent()};body.addView(gain)
        gain.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(bar:SeekBar,p:Int,user:Boolean){playback.setVolume(p)}
            override fun onStartTrackingTouch(bar:SeekBar){}
            override fun onStopTrackingTouch(bar:SeekBar){}
        })
        playback.attachControls(time,seek,audioStatus)
    }
    private fun render(){
        playback.resetView();persistSession()
        colors=nativePalette(nativeSettings(theme,accent,scale,compact))?.takeIf{it.size==5}?:error("palette")
        root=column().apply{setBackgroundColor(colors[0]);setPadding(dp(16),dp(12),dp(16),dp(12))}
        root.setOnApplyWindowInsetsListener{v,insets->
            v.setPadding(dp(16)+insets.systemWindowInsetLeft,dp(12)+insets.systemWindowInsetTop,dp(16)+insets.systemWindowInsetRight,dp(12)+insets.systemWindowInsetBottom);insets
        }
        setContentView(root);root.requestApplyInsets()
        root.addView(label("VEYRA  /  STUDIO",22,colors[4]))
        root.addView(label(diagnostics.coreStatus()+"  ·  Workspace preview",13,colors[3]))
        val wide=resources.configuration.screenWidthDp>=700
        val content=LinearLayout(this).apply{orientation=if(wide)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL}
        root.addView(content,LinearLayout.LayoutParams(-1,0,1f))
        val nav=column()
        if(wide)content.addView(nav,LinearLayout.LayoutParams(dp(190),-1))
        else{val scroll=HorizontalScrollView(this);nav.orientation=LinearLayout.HORIZONTAL;scroll.addView(nav);content.addView(scroll,LinearLayout.LayoutParams(-1,-2))}
        for(n in nativeWorkspaces().split('|')){
            val lp=LinearLayout.LayoutParams(if(wide)-1 else -2,-2).apply{setMargins(dp(3),dp(3),dp(3),dp(3))}
            nav.addView(action(n,n==workspace){workspace=n;render()},lp)
        }
        val scroll=ScrollView(this);body=column().apply{setPadding(dp(12),dp(4),dp(12),dp(8))};scroll.addView(body)
        content.addView(scroll,if(wide)LinearLayout.LayoutParams(0,-1,1f) else LinearLayout.LayoutParams(-1,0,1f))
        body.addView(label(workspace,28,colors[2]))
        when(workspace){
            "Settings"->settings()
            "Projects"->projectsHub()
            else->{
                if(selectedProject!=0L){body.addView(label("Active project #"+selectedProject,18,colors[2]));body.addView(action("Project settings",true,::activeSettings))}
                if(workspace=="Edit"){
                    val status=label("Initializing Vulkan preview…",15,colors[3]);body.addView(status)
                    val preview=SurfaceView(this);body.addView(preview,LinearLayout.LayoutParams(-1,dp(300)))
                    playback.attach(VulkanPreview(preview,status))
                    body.addView(action("Decoder diagnostics",false){
                        playback.summary()?.let{summary->AlertDialog.Builder(this).setTitle("Decoder diagnostics").setMessage(summary).setNeutralButton("Share report"){_,_->diagnostics.shareDiagnostics(summary)}.setPositiveButton("OK",null).show()}
                    })
                    playbackControls();body.addView(action("Show GPU test pattern",false){playback.clearPreview()})
                    if(selectedProject!=0L){timelinePanel();mediaLibrary()}
                    playback.restorePreview()
                }else{body.addView(label("Workspace reserved for "+workspace,18,colors[2]));body.addView(label("Editing engine integration is not available in this workspace.",15,colors[3]))}
            }
        }
    }
    private fun choice(heading:String,options:Array<String>,current:String,cb:(String)->Unit){
        body.addView(label(heading,17,colors[2]));val row=column()
        for(item in options)row.addView(action(item,item==current){cb(item)},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
        body.addView(row)
    }
    private fun settings(){
        body.addView(action("Run engine diagnostics",true){diagnostics.combined()})
        body.addView(action("Export project backup",true){backupPicker(true)})
        body.addView(action("Restore project backup",false){backupPicker(false)})
        body.addView(action("Check for updates",true,::checkUpdates))
        body.addView(action("Vulkan GPU diagnostics",true,::gpuDiagnostics))
        body.addView(action("GPU compositor pixel test",true){diagnostics.compositor()})
        body.addView(action("Trim idle GPU textures",false){diagnostics.maintain(false,true)})
        body.addView(action("Release GPU resources",false){diagnostics.maintain(true,true)})
        choice("Theme",arrayOf("Midnight","Amoled","Light"),theme){theme=it;save()}
        choice("Accent",arrayOf("Violet","Blue","Teal","Rose"),accent){accent=it;save()}
        choice("Interface scale",arrayOf("85","100","115","130"),scale.toString()){scale=it.toInt();save()}
        body.addView(Switch(this).apply{text="Compact spacing";setTextColor(colors[2]);isChecked=compact;setOnCheckedChangeListener{_,c->compact=c;save()}})
        body.addView(action("Reset appearance",false){theme="Midnight";accent="Violet";scale=100;compact=false;save()})
    }
    private fun callProjects(action:String,id:Long,name:String,w:Int=0,h:Int=0,fps:Int=0):JSONObject?=
        try{store.projects(action,id,name,w,h,fps)}catch(e:Exception){toast(e.message?:"Project operation failed",true);null}
    private fun mutate(action:String,id:Long,name:String=""){
        if(callProjects(action,id,name)!=null){
            if(action=="delete"){playback.forgetPreview(id);if(selectedProject==id){selectedProject=0;workspace="Projects"}}
            render()
        }
    }
    private fun nameDialog(title:String,initial:String,accept:(String)->Unit){
        val input=EditText(this).apply{setSingleLine(true);setText(initial)}
        AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save"){_,_->accept(input.text.toString())}.show()
    }
    private fun numberField(form:LinearLayout,title:String,value:Int):EditText{
        form.addView(TextView(this).apply{text=title})
        return EditText(this).apply{setSingleLine(true);inputType=InputType.TYPE_CLASS_NUMBER;setText(value.toString());form.addView(this)}
    }
    private fun compositionDialog(id:Long,p:JSONObject?){
        val creating=id==0L
        val form=column().apply{setPadding(dp(20),dp(8),dp(20),dp(8))}
        val name=EditText(this).apply{setSingleLine(true);hint="Project name";setText(if(creating)"Untitled Project" else p?.optString("name")?:"")}
        if(creating)form.addView(name)
        form.addView(TextView(this).apply{text="Resolution / aspect ratio presets"})
        val sizes=arrayOf("Custom / current","1920 × 1080 (16:9)","1080 × 1920 (9:16)","3840 × 2160 (16:9)","2160 × 3840 (9:16)","1080 × 1080 (1:1)","2560 × 1440 (16:9)","1440 × 1080 (4:3)","2520 × 1080 (21:9)")
        val dims=arrayOf(intArrayOf(0,0),intArrayOf(1920,1080),intArrayOf(1080,1920),intArrayOf(3840,2160),intArrayOf(2160,3840),intArrayOf(1080,1080),intArrayOf(2560,1440),intArrayOf(1440,1080),intArrayOf(2520,1080))
        val preset=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_item,sizes).apply{setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)}}
        form.addView(preset)
        val width=numberField(form,"Width (pixels)",p?.optInt("width",1920)?:1920)
        val height=numberField(form,"Height (pixels)",p?.optInt("height",1080)?:1080)
        val fps=numberField(form,"Frame rate (FPS, 1–120)",p?.optInt("fps_num",30)?:30)
        preset.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,v:View?,position:Int,item:Long){if(position>0){width.setText(dims[position][0].toString());height.setText(dims[position][1].toString())}}
        }
        val scroll=ScrollView(this).apply{addView(form)}
        val dialog=AlertDialog.Builder(this).setTitle(if(creating)"New project" else "Project settings").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton(if(creating)"Create" else "Save",null).create()
        dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
            try{
                val w=width.text.toString().toInt();val h=height.text.toString().toInt();val f=fps.text.toString().toInt()
                if(w !in 1..7680||h !in 1..7680||f !in 1..120)toast("Dimensions 1–7680; FPS 1–120",true)
                else if(callProjects(if(creating)"create" else "settings",id,name.text.toString(),w,h,f)!=null){dialog.dismiss();render()}
            }catch(_:NumberFormatException){toast("Enter valid width, height and FPS",true)}
        }}
        dialog.show()
    }
    private fun activeSettings(){
        val entries=callProjects("open",selectedProject,"")?.optJSONArray("entries")?:return
        for(i in 0 until entries.length()){val e=entries.optJSONObject(i)?:continue;if(e.optLong("id")==selectedProject){e.optJSONObject("project")?.let{compositionDialog(selectedProject,it)};return}}
    }
    private fun projectsHub(){
        body.addView(label("Your creative workspace",20,colors[2]));body.addView(action("+ New project",true){compositionDialog(0,null)})
        val tabs=LinearLayout(this);body.addView(HorizontalScrollView(this).apply{addView(tabs)})
        for(f in arrayOf("All","Favorites","Archived","Trash"))tabs.addView(action(f,f==filter){filter=f;render()})
        val search=EditText(this).apply{setSingleLine(true);hint="Search projects";setTextColor(colors[2]);setHintTextColor(colors[3]);setText(query)}
        body.addView(search)
        val cards=column();body.addView(cards)
        val data=callProjects("list",0,"")
        if(data==null){cards.addView(label("Project catalog unavailable. Existing data has not been overwritten.",15,colors[3]));return}
        val entries=data.optJSONArray("entries")
        fun populate(){
            cards.removeAllViews();var count=0
            if(entries!=null)for(i in entries.length()-1 downTo 0){
                val e=entries.optJSONObject(i)?:continue;val p=e.optJSONObject("project")?:continue
                val id=e.optLong("id");val n=p.optString("name");val deleted=e.optBoolean("deleted");val archived=e.optBoolean("archived");val fav=e.optBoolean("favorite")
                val show=if(filter=="Trash")deleted else !deleted&&(if(filter=="Archived")archived else !archived&&(filter!="Favorites"||fav))
                if(!show||!n.lowercase(Locale.ROOT).contains(query.lowercase(Locale.ROOT)))continue
                count++
                val card=column().apply{background=bg(colors[1],14)};cards.addView(card,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
                card.addView(label((if(fav)"★  " else "")+n,20,colors[2]))
                val fps=if(p.optInt("fps_den")==1)p.optInt("fps_num").toString() else "${p.optInt("fps_num")}/${p.optInt("fps_den")}"
                card.addView(label("${p.optInt("width")} × ${p.optInt("height")}  ·  $fps FPS  ·  Local",14,colors[3]))
                val actions=LinearLayout(this);card.addView(actions)
                if(deleted)actions.addView(action("Restore",true){mutate("restore",id)})
                else{
                    actions.addView(action("Open",true){if(callProjects("open",id,"")!=null){selectedProject=id;workspace="Edit";render()}})
                    actions.addView(action("More",false){
                        val opts=arrayOf("Rename","Duplicate",if(fav)"Unfavorite" else "Favorite",if(archived)"Unarchive" else "Archive","Move to trash","Project settings")
                        AlertDialog.Builder(this).setTitle(n).setItems(opts){_,index->
                            when(index){
                                0->nameDialog("Rename",n){mutate("rename",id,it)}
                                1->mutate("duplicate",id)
                                2->mutate("favorite",id)
                                3->mutate("archive",id)
                                4->AlertDialog.Builder(this).setMessage("Move project to trash? Original media is untouched.").setNegativeButton("Cancel",null).setPositiveButton("Move"){_,_->mutate("delete",id)}.show()
                                5->compositionDialog(id,p)
                            }
                        }.show()
                    })
                }
            }
            if(count==0)cards.addView(label("No projects here",16,colors[3]))
        }
        search.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){query=s?.toString()?:"";populate()}
            override fun afterTextChanged(s:Editable?){}
        });populate()
    }
    private fun gpuDiagnostics(){
        if(diagnostics.isBusy()){toast("GPU test already running");return}
        val target=body;val status=label("Running Vulkan render and pixel verification…",15,colors[2]);target.addView(status)
        diagnostics.gpu(target,status,dp(180)){body===target}
    }
    private fun checkUpdates(){
        if(updates.isBusy())return
        val target=body;val status=label("Checking GitHub Releases…",15,colors[2]);target.addView(status)
        updates.check(status){body===target}
    }
    private fun backupPicker(export:Boolean){
        val intent=Intent(if(export)Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(if(export)"application/json" else "*/*")
        if(export)intent.putExtra(Intent.EXTRA_TITLE,"Veyra-projects-"+System.currentTimeMillis()+".json")
        try{startActivityForResult(intent,if(export)BACKUP_EXPORT else BACKUP_IMPORT)}catch(_:Exception){toast("File picker unavailable",true)}
    }
    override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        if(!initialized)return
        if(request==ExportController.PICK){exports.result(result,data);return}
        if(request==MEDIA_PICK){if(result==RESULT_OK&&data!=null)importPickedMedia(data,mediaPickerProject);mediaPickerProject=0;persistSession();return}
        if(request!=BACKUP_EXPORT&&request!=BACKUP_IMPORT||result!=RESULT_OK)return
        val uri=data?.data?:return
        if(request==BACKUP_IMPORT)AlertDialog.Builder(this).setTitle("Restore project backup").setMessage("Import copies of all projects, including archived and trashed projects. Existing projects will not be overwritten. Repeated imports create copies.").setNegativeButton("Cancel",null).setPositiveButton("Restore"){_,_->performBackup(request,uri)}.show()
        else performBackup(request,uri)
    }
    private var backupBusy=false
    private fun performBackup(request:Int,uri:Uri){
        val export=request==BACKUP_EXPORT
        if(backupBusy)return
        backupBusy=true
        var count=0
        store.durableAction({count=store.backup(export,uri)}){error->
            backupBusy=false
            if(alive()){
                if(!export)render()
                if(error==null)toast(if(export)"Exported $count projects. Keep this file outside the app." else "Restored $count projects",true)
                else AlertDialog.Builder(this).setTitle("Backup operation incomplete").setMessage((error.message?:"Unknown error")+if(export)"" else "\nCheck the project list before retrying; imported copies may already exist.").setPositiveButton("OK",null).show()
            }
        }
    }
    override fun onTrimMemory(level:Int){super.onTrimMemory(level);if(initialized)diagnostics.maintain(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,false)}
    override fun onPause(){saveUi.removeCallbacks(saveCheck);if(initialized){playback.onPause();persistSession();try{store.flushInBackground()}catch(e:Exception){toast("Save request failed: "+e.message,true)}};super.onPause()}
    override fun onResume(){super.onResume();if(initialized){playback.onResume();reportSaveError();saveUi.postDelayed(saveCheck,1000)}}
    private val saveUi=android.os.Handler(android.os.Looper.getMainLooper())
    private var lastSaveError:String?=null
    private fun reportSaveError(){
        val error=try{val s=store.saveStatus();if(s.isNull("save_error"))null else s.optString("save_error")}catch(e:Exception){e.message}
        if(!error.isNullOrEmpty()&&error!=lastSaveError)toast("Autosave failed; retrying: "+error,true)
        lastSaveError=error
    }
    private val saveCheck=object:Runnable{
        override fun run(){if(initialized){reportSaveError();saveUi.postDelayed(this,1000)}}
    }
    override fun onDestroy(){saveUi.removeCallbacks(saveCheck);if(initialized){exports.destroy(isChangingConfigurations);playback.destroy()};super.onDestroy()}
    private fun pickMedia(){
        if(selectedProject==0L)return
        mediaPickerProject=selectedProject;persistSession()
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("video/*","audio/*","image/*")).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        try{startActivityForResult(intent,MEDIA_PICK)}catch(_:Exception){mediaPickerProject=0;persistSession();toast("File picker unavailable",true)}
    }
    private fun importPickedMedia(data:Intent,id:Long){
        if(id==0L)return
        toast("Reading media metadata…")
        store.importMedia(id,data,object:ProjectStore.ImportCallback{
            override fun completed(added:Int,refreshed:Int,errors:List<String>){
                if(!alive())return
                if(selectedProject==id&&workspace=="Edit")render()
                toast("$added added, $refreshed refreshed, ${errors.size} failed",true)
                if(errors.isNotEmpty())AlertDialog.Builder(this@MainActivity).setTitle("Some files could not be imported").setMessage(errors.joinToString("\n")).setPositiveButton("OK",null).show()
            }
            override fun failed(message:String){if(alive())toast(message,true)}
        })
    }
    private fun timelineCall(req:JSONObject):JSONObject?=try{store.timeline(selectedProject,req)}catch(e:Exception){toast(e.message?:"Timeline operation failed",true);null}
    private fun command(action:String,vararg pairs:Any?)=ProjectStore.command(action,*pairs)
    private fun editTimeline(req:JSONObject){playback.stop();if(timelineCall(req)!=null)render()}
    private fun appendToTrack(uri:String){
        val tracks=timelineCall(command("list"))?.optJSONObject("project")?.optJSONArray("tracks")
        if(tracks==null||tracks.length()==0){toast("Add a track first");return}
        val names=Array(tracks.length()){tracks.optJSONObject(it)?.optString("name")?:"Track"}
        AlertDialog.Builder(this).setTitle("Append to track").setItems(names){_,i->editTimeline(command("append","track",i,"uri",uri))}.show()
    }
    private fun mediaName(uri:String,catalog:JSONObject?):String{
        val es=catalog?.optJSONArray("entries")?:return "Clip"
        for(i in 0 until es.length()){
            val e=es.optJSONObject(i)?:continue
            if(e.optLong("id")!=selectedProject)continue
            val ms=e.optJSONArray("media")?:continue
            for(k in 0 until ms.length()){val m=ms.optJSONObject(k)?:continue;if(uri==m.optString("uri"))return m.optString("name","Clip")}
        }
        return "Clip"
    }
    private fun exportOptions(plan:JSONArray,project:JSONObject){
        if(exports.busy()){toast("An export is already running");return}
        val form=column().apply{setPadding(dp(12),dp(8),dp(12),dp(8))}
        form.addView(label("MP4 · H.264 video / AAC audio",16,colors[2]))
        form.addView(label("Source frame cadence; project FPS conversion is not applied yet.",13,colors[3]))
        val width=numberField(form,"Output width (even pixels)",project.optInt("width",1920))
        val height=numberField(form,"Output height (even pixels)",project.optInt("height",1080))
        val audio=CheckBox(this).apply{text="Include original clip audio";isChecked=true};form.addView(audio)
        form.addView(label("Fit video within output size; black bars may appear. Device codec support determines available export formats.",13,colors[3]))
        val dialog=AlertDialog.Builder(this).setTitle("Export timeline").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Render MP4",null).create()
        dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
            try{val a=width.text.toString().toInt();val b=height.text.toString().toInt()
                if(a !in 2..3840||b !in 2..3840||a%2!=0||b%2!=0||a.toLong()*b>8294400L)throw NumberFormatException()
                val includeAudio=audio.isChecked
                dialog.dismiss()
                store.durableAction({}){error->
                    if(alive()){if(error==null)exports.start(plan,a,b,includeAudio) else toast("Save before export failed: "+error.message,true)}
                }
            }catch(_:NumberFormatException){toast("Use even dimensions up to 4K UHD pixels",true)}
        }};dialog.show()
    }
    private fun compositeExportOptions(project:JSONObject){
        if(exports.busy())return
        val form=column();val w=project.optInt("width",1920);val h=project.optInt("height",1080)
        val scale=minOf(1.0,1920.0/w,1920.0/h,sqrt(2073600.0/(w.toDouble()*h)))
        val width=numberField(form,"Output width",maxOf(2,((w*scale).toInt()/2)*2))
        val height=numberField(form,"Output height",maxOf(2,((h*scale).toInt()/2)*2))
        form.addView(label("Experimental H.264 video-only export. No sound. Two overlapping 1080p sources, up to 10 minutes. Requires flexible YUV encoder support.",13,colors[3]))
        AlertDialog.Builder(this).setTitle("Export composition without audio").setView(form).setNegativeButton("Cancel",null).setPositiveButton("Render silent MP4"){_,_->
            try{
                val plan=store.compositeExportPlan(selectedProject,width.text.toString().toInt(),height.text.toString().toInt())
                store.durableAction({}){error->
                    if(alive()){if(error==null)exports.startComposite(plan) else toast("Save before export failed: "+error.message,true)}
                }
            }catch(e:Exception){toast(e.message?:"Export failed",true)}
        }.show()
    }
    private fun transformDialog(clip:JSONObject){
        val style=clip.optJSONObject("style")
        val keys=arrayOf("x","y","scale_x","scale_y","rotation_deg","opacity")
        val captions=arrayOf("Center X (0–1)","Center Y (0–1)","Scale X (1 = fit)","Scale Y (1 = fit)","Clockwise rotation (degrees)","Opacity (0–1)")
        val defaults=doubleArrayOf(0.5,0.5,1.0,1.0,0.0,1.0)
        val form=column()
        val fields=Array(keys.size){i->
            form.addView(label(captions[i],14,colors[2]))
            EditText(this).apply{setSingleLine(true);inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED;setText((style?.optDouble(keys[i],defaults[i])?:defaults[i]).toString());form.addView(this)}
        }
        val blend=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Normal","Add"));setSelection(if(style?.optString("blend")=="add")1 else 0)};form.addView(blend)
        val scroll=ScrollView(this).apply{addView(form)}
        val d=AlertDialog.Builder(this).setTitle("Layer transform").setView(scroll).setNegativeButton("Cancel",null).setNeutralButton("Reset"){_,_->editTimeline(command("set_style","id",clip.optLong("id"),"style",commandStyle(defaults,"normal")))}.setPositiveButton("Apply",null).create()
        d.setOnShowListener{d.getButton(-1).setOnClickListener{
            try{
                val vals=DoubleArray(keys.size){fields[it].text.toString().toDouble()}
                if(vals.any{!it.isFinite()}||abs(vals[0])>8||abs(vals[1])>8||vals[2] !in 0.001..16.0||vals[3] !in 0.001..16.0||abs(vals[4])>36000||vals[5] !in 0.0..1.0)throw NumberFormatException()
                val cmd=command("set_style","id",clip.optLong("id"),"style",commandStyle(vals,if(blend.selectedItemPosition==1)"add" else "normal"))
                playback.stop();if(timelineCall(cmd)!=null){d.dismiss();render()}
            }catch(_:NumberFormatException){toast("Invalid transform values")}
        }};d.show()
    }
    private fun commandStyle(v:DoubleArray,blend:String)=JSONObject().put("x",v[0]).put("y",v[1]).put("scale_x",v[2]).put("scale_y",v[3]).put("rotation_deg",v[4]).put("opacity",v[5]).put("blend",blend)
    private fun previewComposite(frame:Long){
        if(exports.busy())return
        val plan=try{store.layerPlan(selectedProject,frame)}catch(e:Exception){toast(e.message?:"Preview unavailable",true);return}
        val token=playback.newRequest();val cancel=AtomicBoolean(false);playback.registerCancel(cancel)
        val progress=AlertDialog.Builder(this).setTitle("Rendering composition frame $frame").setMessage("Decoding bounded preview frames and compositing on Vulkan…").setNegativeButton("Cancel"){_,_->cancel.set(true)}.create()
        progress.setOnCancelListener{cancel.set(true)};progress.show()
        PlaybackController.WORKER.execute{
            var image:Bitmap?=null;var error:String?=null
            try{if(!cancel.get())image=LayerPreview.render(applicationContext,plan,cancel)}
            catch(_:CancellationException){}catch(e:Exception){error=e.message}catch(e:LinkageError){error=e.message}
            val result=image;val failure=error
            runOnUiThread{
                if(!alive()||!playback.isCurrent(token)||cancel.get()){result?.recycle();if(alive())progress.dismiss();return@runOnUiThread}
                progress.dismiss()
                if(result==null){AlertDialog.Builder(this).setTitle("Composition preview failed").setMessage(failure?:"No frame").setPositiveButton("OK",null).show();return@runOnUiThread}
                val layout=column();layout.addView(label("Approximate still preview · video layers only · ${plan.optJSONArray("layers")?.length()?:0} layers",13,colors[3]))
                val view=ImageView(this).apply{setImageBitmap(result);adjustViewBounds=true;scaleType=ImageView.ScaleType.FIT_CENTER}
                layout.addView(view,LinearLayout.LayoutParams(-1,dp(360)))
                val dialog=AlertDialog.Builder(this).setTitle("Composition · frame $frame").setView(layout).setPositiveButton("Close",null).create()
                dialog.setOnDismissListener{view.setImageDrawable(null);result.recycle()};dialog.show()
            }
        }
    }
    private fun timelinePanel(){
        val data=timelineCall(command("list"))?:return;val project=data.optJSONObject("project")?:return;val tracks=project.optJSONArray("tracks")?:return
        val catalog=callProjects("open",selectedProject,"")
        val duration=data.optLong("duration_frames")
        body.addView(label("Timeline · $duration frames",20,colors[2]))
        val tools=LinearLayout(this);body.addView(HorizontalScrollView(this).apply{addView(tools)})
        tools.addView(action("+ Track",true){nameDialog("Track name","Track "+(tracks.length()+1)){editTimeline(command("add_track","name",it))}})
        if(data.optBoolean("can_undo"))tools.addView(action("Undo",true){editTimeline(command("undo"))})
        if(data.optBoolean("can_redo"))tools.addView(action("Redo",true){editTimeline(command("redo"))})
        val plan=data.optJSONArray("preview_plan")
        if(plan!=null&&plan.length()>0){tools.addView(action("Play timeline",true){playback.startTimeline(plan,0,true)});tools.addView(action("Export MP4",true){exportOptions(plan,project)})}
        else body.addView(label("Timeline playback: "+data.optString("preview_error","unavailable"),13,colors[3]))
        val live=data.optJSONObject("live_plan")
        if(live!=null){tools.addView(action("Play composition (silent)",true){playback.startComposite(live,0,true)});tools.addView(action("Export composition (silent)",true){compositeExportOptions(project)})}
        else if(duration>0)body.addView(label("Live composition: "+data.optString("live_error","unavailable"),13,colors[3]))
        if(duration>0)tools.addView(action("Composite frame",true){timelineNumbers("Preview composition frame",arrayOf("Frame (0–${duration-1})"),longArrayOf(0)){previewComposite(it[0])}})
        if(exports.canSave())tools.addView(action("Save last export",false){exports.pick()})
        for(ti in 0 until tracks.length()){
            val track=tracks.optJSONObject(ti)?:continue
            body.addView(label(track.optString("name"),15,colors[2]))
            val clips=LinearLayout(this);body.addView(HorizontalScrollView(this).apply{addView(clips)})
            val arr=track.optJSONArray("clips")
            if(arr==null||arr.length()==0){clips.addView(label("Empty track",13,colors[3]));continue}
            for(ci in 0 until arr.length()){
                val c=arr.optJSONObject(ci)?:continue;val len=c.optLong("duration");val start=c.optLong("start");val name=mediaName(c.optString("media"),catalog)
                val tile=action("$name · ${len}f\n$start → ${start+len}",true){clipMenu(c,ti,ci,arr,tracks.length())}
                clips.addView(tile,LinearLayout.LayoutParams(dp((len/2).coerceIn(110,260).toInt()),-2).apply{setMargins(dp(2),dp(2),dp(2),dp(2))})
            }
        }
    }
    private fun timelineNumbers(title:String,names:Array<String>,initial:LongArray,accept:(LongArray)->Unit){
        val form=column()
        val fields=Array(names.size){i->form.addView(label(names[i],14,colors[2]));EditText(this).apply{inputType=InputType.TYPE_CLASS_NUMBER;setText(initial[i].toString());form.addView(this)}}
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(form).setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create()
        dialog.setOnShowListener{dialog.getButton(-1).setOnClickListener{
            try{val values=LongArray(fields.size){fields[it].text.toString().toLong()};if(values.any{it<0})throw NumberFormatException();dialog.dismiss();accept(values)}
            catch(_:NumberFormatException){toast("Enter non-negative frame numbers")}
        }};dialog.show()
    }
    private fun clipMenu(c:JSONObject,track:Int,index:Int,clips:JSONArray,trackCount:Int){
        val id=c.optLong("id");val start=c.optLong("start");val len=c.optLong("duration")
        val options=arrayOf("Trim source range","Split at timeline frame","Move to track / frame","Reorder on track (compact)","Merge with next","Remove clip","Transform / opacity")
        AlertDialog.Builder(this).setTitle("Clip #$id").setItems(options){_,i->
            when(i){
                0->timelineNumbers("Trim",arrayOf("Source in (frames)","Duration (frames)"),longArrayOf(c.optLong("source_in"),len)){editTimeline(command("trim","id",id,"source_in",it[0],"duration",it[1]))}
                1->timelineNumbers("Split",arrayOf("Timeline frame"),longArrayOf(start+len/2)){editTimeline(command("split","id",id,"at",it[0]))}
                2->timelineNumbers("Move",arrayOf("Track number (1–$trackCount)","Start frame"),longArrayOf(track.toLong()+1,start)){if(it[0] !in 1L..trackCount.toLong())toast("Invalid track") else editTimeline(command("move","id",id,"track",it[0]-1,"start",it[1]))}
                3->timelineNumbers("Reorder",arrayOf("Clip position (1–${clips.length()})"),longArrayOf(index.toLong()+1)){if(it[0] !in 1L..clips.length().toLong())toast("Invalid position") else editTimeline(command("reorder","id",id,"index",it[0]-1))}
                4->{val next=clips.optJSONObject(index+1);if(next!=null)editTimeline(command("merge","left",id,"right",next.optLong("id")))else toast("No next clip")}
                5->AlertDialog.Builder(this).setTitle("Remove clip?").setMessage("Original media remains unchanged.").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->editTimeline(command("remove","id",id))}.show()
                6->transformDialog(c)
            }
        }.show()
    }
    private fun mediaLibrary(){
        val id=selectedProject
        body.addView(label("Project media",20,colors[2]));body.addView(action("+ Import media",true,::pickMedia))
        val entries=callProjects("open",id,"")?.optJSONArray("entries")?:return
        var media:JSONArray?=null
        for(i in 0 until entries.length()){val e=entries.optJSONObject(i)?:continue;if(e.optLong("id")==id){media=e.optJSONArray("media");break}}
        if(media==null||media.length()==0){body.addView(label("No imported media",14,colors[3]));return}
        for(i in 0 until media.length()){
            val m=media.optJSONObject(i)?:continue
            val uri=m.optString("uri");val name=m.optString("name");val mime=m.optString("mime")
            val card=column().apply{background=bg(colors[1],10)};body.addView(card)
            card.addView(label(name,16,colors[2]))
            val details=buildString{
                append(mime)
                if(m.has("width")&&!m.isNull("width"))append(" · ${m.optInt("width")} × ${m.optInt("height")}")
                if(!m.isNull("duration_ms"))append(" · "+String.format(Locale.ROOT,"%.3f s",m.optLong("duration_ms")/1000.0))
                if(!m.isNull("fps"))append(" · ${m.optDouble("fps")} FPS (metadata)")
                if(!m.isNull("rotation"))append(" · ${m.optInt("rotation")}°")
                if(!m.isNull("size_bytes"))append(" · "+android.text.format.Formatter.formatFileSize(this@MainActivity,m.optLong("size_bytes")))
                if(!m.isNull("video_codec"))append("\n"+m.optString("video_codec"))
                if(!m.isNull("audio_codec"))append(" · "+m.optString("audio_codec"))
                if(!m.isNull("sample_rate"))append(" · ${m.optInt("sample_rate")} Hz")
                if(!m.isNull("channels"))append(" · ${m.optInt("channels")} ch")
            }
            card.addView(label(details,13,colors[3]));val status=label("Checking source…",13,colors[3]);card.addView(status)
            store.checkAccessible(uri){ok->if(!isDestroyed&&status.isAttachedToWindow)status.text=if(ok)"Source available" else "Missing or inaccessible source — import again"}
            if(mime.startsWith("video/")){
                card.addView(action("Preview video frame",true){playback.setDuration(m.optLong("duration_ms").coerceAtLeast(0)*1000);playback.previewVideo(uri)})
                card.addView(action("Test video decoder",true){playback.testDecoder(uri,name)})
            }
            if(mime.startsWith("video/")||mime.startsWith("audio/"))card.addView(action("+ Add to timeline",true){appendToTrack(uri)})
            card.addView(action("Remove from project",false){
                AlertDialog.Builder(this).setTitle("Remove media?").setMessage("The original file will not be deleted.").setNegativeButton("Cancel",null).setPositiveButton("Remove"){_,_->
                    try{store.media(id,"remove",uri);if(uri==playback.savedPreview(id))playback.forgetPreview(id);render()}catch(e:Exception){toast(e.message?:"Media operation failed",true)}
                }.show()
            })
        }
    }
}
