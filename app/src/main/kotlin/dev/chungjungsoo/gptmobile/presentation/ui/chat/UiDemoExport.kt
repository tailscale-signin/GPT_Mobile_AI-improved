package dev.chungjungsoo.gptmobile.presentation.ui.chat

import java.security.MessageDigest
import java.util.Base64

/** Host-owned runtime only. Model strings are transported as data and placed with textContent. */
internal object UiDemoExport {
    private fun bytes(json: String): String = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))

    private fun hash(text: String): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    )

    fun html(json: String, viewport: Int = 0): String {
        val width = viewport.takeIf { it in setOf(390, 768, 1280) }?.toString() ?: "device-width,initial-scale=1"
        val csp = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'; connect-src 'none'; object-src 'none'; " +
            "script-src 'sha256-" + hash(runtime) + "'; style-src 'sha256-" + hash(style) + "'"
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"$csp\">" +
            "<meta name=\"viewport\" content=\"width=$width\"><title>Nexus UI demo</title><style>$style</style></head>" +
            "<body><main class=\"frame\"><header class=\"toolbar\">Interactive demo <button id=\"reset\">Reset</button></header><div id=\"screen\"></div></main>" +
            "<span hidden id=\"snapshot\">" + bytes(json) + "</span><script>" + runtime + "</script></body></html>"
    }

    private val style = """
        :root{color-scheme:dark;--bg:#040a0e;--fg:#ecf4f6;--soft:#a3b6be;--line:#233037;--mint:#8ee8dd;--panel:#0b141a;--code:ui-monospace,Consolas,monospace}
        *{box-sizing:border-box}
        body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.55 DM,system-ui,sans-serif;-webkit-font-smoothing:antialiased}
        button,select,input{font:inherit;color:inherit}button,a,select,input[type=range]{touch-action:manipulation;cursor:pointer}
        button{display:inline-flex;align-items:center;justify-content:center;gap:8px;border:0;background:transparent;padding:0;transition:background .17s,color .17s,transform .17s}
        button:active{transform:scale(.98)}:focus-visible{outline:3px solid #589cff;outline-offset:3px}
        a{color:var(--mint);text-decoration:none}a:hover{text-decoration:underline;text-underline-offset:4px}svg{display:block;flex-shrink:0}
        h1,h2,h3,p{margin:0}h1,h2,h3{line-height:1.1;letter-spacing:-.045em}p,li,td{color:var(--soft)}strong{color:var(--fg)}
        .frame{border:1px solid #2c4149;border-radius:19px;background:var(--bg);overflow:hidden;container-type:inline-size}
        .surface{position:relative;isolation:isolate;padding:20px 24px 18px;--tint:var(--mint);--base:#0b1c22;--local:#f1fbfd;--dim:#abc2c8;--rule:#294047;--box:#142b31;--buttonText:#0b171b;background:var(--base);color:var(--local);font-size:15px;line-height:1.35;transition:background .24s ease;overflow-wrap:anywhere}
        .surface[data-theme=lilac]{--base:#191628;--box:#302742;--tint:#c7adff;--rule:#413650;--dim:#cbc1e3}
        .surface[data-theme=amber]{--base:#181a1e;--box:#2e2c29;--tint:#ffbd82;--rule:#403c36;--dim:#ddcec0}
        .surface[data-theme=paper]{--base:#f1eee6;--tint:#c1431a;--local:#171717;--box:#e1dcd0;--dim:#47433d;--rule:#d5d1c7;--buttonText:white;color-scheme:light}
        .surface[data-theme=ink]{--base:#15141b;--tint:#d1f893;--box:#272733;--rule:#464644;--dim:#c1bdc9}
        .titlerow{display:flex;align-items:center;justify-content:space-between;gap:12px}.titlerow h3{font-size:22px;letter-spacing:-.038em}
        .badge{font:10px var(--code);letter-spacing:1.3px;color:var(--dim);text-transform:uppercase;display:flex;align-items:center;gap:6px}.badge svg{width:14px;height:14px}
        .wave{width:100%;height:66px;margin:8px 0 0;overflow:visible;color:var(--tint)}.wave line{transition:y1 .12s ease,y2 .12s ease}
        .row{min-height:49px;display:flex;align-items:center;justify-content:space-between;gap:9px;width:100%;text-align:left}.row+.row{border-top:1px solid var(--rule)}.row>span:first-child{flex:1}
        .track{background:#455761;border-radius:100px;width:46px;height:27px;box-shadow:inset 0 0 0 1px #ffffff17;flex-shrink:0;display:flex;align-items:center}
        .track:after{content:'';width:19px;height:19px;background:#d9e6e9;border-radius:100px;margin-left:4px;transition:transform .22s ease}
        [aria-checked=true] .track{background:var(--tint)}[aria-checked=true] .track:after{transform:translateX(19px);background:var(--base)}
        .slider{display:grid;grid-template-columns:auto 1fr auto;gap:16px}.slider output{color:var(--tint);font-weight:700;font-variant-numeric:tabular-nums;text-align:right;min-width:43px}
        .slider input{appearance:none;-webkit-appearance:none;height:44px;min-width:0;width:100%;margin:0;background:linear-gradient(90deg,var(--tint) var(--pc),var(--rule) var(--pc)) no-repeat left center / 100% 6px}
        .slider input::-webkit-slider-thumb{appearance:none;width:17px;height:17px;border-radius:50%;background:var(--tint);box-shadow:0 0 0 4px color-mix(in srgb,var(--tint) 14%,transparent)}
        .slider input::-moz-range-thumb{background:var(--tint);width:17px;height:17px;border:0;border-radius:50%}
        .primary{background:var(--tint);color:var(--buttonText);font-weight:700;border-radius:12px;min-height:46px;width:100%;padding:10px 14px;margin-top:12px}.primary:hover{filter:brightness(1.08)}
        .pickerRow{min-height:73px}.choice{background:var(--box);border:1px solid var(--rule);border-radius:11px;min-height:45px;padding:5px 13px;min-width:123px;color:var(--tint);justify-content:space-between;font-weight:700}
        .choices{display:flex;gap:3px;background:var(--box);padding:3px;border-radius:12px;flex-wrap:wrap}
        .choices button{white-space:nowrap;min-height:40px;padding:0 13px;font-size:14px;border-radius:10px;flex:1;color:var(--dim)}.choices [aria-pressed=true]{color:var(--local);background:var(--base);font-weight:700}
        .dialogLayer{position:absolute;inset:0;background:#04090dc2;backdrop-filter:blur(4px);z-index:4;display:flex;align-items:center;justify-content:center;overflow:auto;padding:16px;animation:fade .2s}
        .popup{background:var(--base);border:1px solid var(--rule);border-radius:18px;padding:21px;max-width:365px;width:100%;box-shadow:0 12px 40px #0004;margin:auto}.popup h3{font-size:21px;line-height:1.15}.popup p,.surface p{font-size:14px;color:var(--dim);margin:10px 0}
        .popActions{display:flex;gap:10px;align-items:stretch;margin-top:14px}.popActions button{flex:1;margin:0;font-size:14px}.cancel,.opt{background:var(--box);border-radius:12px;padding:9px}
        .popmenu{display:grid;padding:7px;gap:3px;max-width:235px}.opt{min-height:49px;justify-content:space-between;background:transparent;padding:10px 15px}.opt:hover,.opt.selected{color:var(--tint);background:var(--box)}
        .web .badge{display:none}.web .headingWrap{display:flex;align-items:center;justify-content:space-between;gap:12px;padding-bottom:12px;border-bottom:1px solid var(--rule);flex-wrap:wrap}
        .web .titlerow h3{font-size:19px;letter-spacing:-.05em}.web .choices{padding:0;background:none}.web .choices button{flex:0 0 auto;font-size:13px;padding:0 12px}.web .choices [aria-pressed=true]{background:var(--local);color:var(--base);border-radius:20px}.web .primary{border-radius:30px;width:fit-content;padding:12px 23px;min-width:120px}
        .hero{display:grid;grid-template-columns:1.02fr 1fr;align-items:center;padding:12px 0 0;gap:5px}.hero h3{font-size:clamp(34px,9cqw,79px);line-height:.93;letter-spacing:-.07em}.hero p{margin-top:15px;max-width:264px}.art{width:100%;max-height:310px;color:var(--tint)}
        .notice{display:flex;background:var(--box);padding:10px 14px;border-radius:10px;margin-top:10px;align-items:center;gap:9px;font-size:14px;color:var(--local)}
        .toolbar{display:flex;gap:10px;align-items:center;justify-content:flex-end;padding:3px 10px;border-top:1px solid var(--line);background:#0a1217}.toolbar button{font-size:13px;min-height:43px;color:#adc0c8;padding:0 7px}.toolbar button:first-child{margin-right:auto}.toolbar button:hover{color:var(--mint)}.toolbar svg{width:16px;height:16px}
        @container(max-width:440px){.surface{padding:16px 15px 13px;font-size:14px}.slider{gap:10px}.hero{padding-top:18px}.hero h3{font-size:9.5cqw}.hero p{font-size:13px}.wave{height:55px}.toolbar{gap:5px;padding-inline:6px}.toolbar button{font-size:12px;gap:6px}.choices button{padding:0 8px;font-size:13px}.titlerow h3{font-size:20px}.web .titlerow h3{font-size:17px}.web .choices button{padding:0 8px}.web .headingWrap{gap:5px}.pickerRow{min-height:60px}.dialogLayer{padding:9px}.popup{padding:16px}.popup h3{font-size:18px}}
        @container(max-width:310px){.pickerRow{flex-wrap:wrap;padding:9px 0}.pickerRow .choices{width:100%}.toolbar button{padding:0 3px}.badge{font-size:9px}.hero{grid-template-columns:1fr}.art{max-height:150px}.hero h3{font-size:32px}}
        @media(prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;transition:none!important}}
        .frame{max-width:1200px;margin:auto}.surface{min-height:calc(100vh - 50px)}.toolbar{justify-content:space-between}
        input[type=text]{font:inherit;width:100%;padding:10px;background:var(--box);border:1px solid var(--rule);border-radius:8px}input[type=checkbox]{width:24px;height:24px}
        .dialogLayer{position:fixed}.popup.sheet{margin:auto auto 0}.choices button{white-space:normal}.row{flex-wrap:wrap}.slider{grid-template-columns:minmax(0,1fr) minmax(72px,1fr) auto}
        section{margin-top:18px}
    """.trimIndent()

    private val runtime = """
        'use strict';
        const $=q=>document.querySelector(q);
        const mk=(tag,cls,content)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(content!==undefined)e.textContent=content;return e};
        const el=(tag,attrs)=>{const e=document.createElementNS('http://www.w3.org/2000/svg',tag);for(const [k,v] of Object.entries(attrs)) e.setAttribute(k,v);return e};
        const icons={voice:'M3 10v4M7 6v12M12 3v18M17 7v10M21 10v4',box:'M12 2 3 7v10l9 5 9-5V7ZM3 7l9 5 9-5M12 12v10M8 4.3l9 5',web:'M4 4h16q2 0 2 2v12q0 2-2 2H4q-2 0-2-2V6q0-2 2-2M2 9h20M6 6.5h.1M9 6.5h.1',right:'m9 5 7 7-7 7',down:'m5 9 7 7 7-7',up:'M12 20V4m-7 7 7-7 7 7',tick:'m4 12 5 5 11-11',undo:'M4 10a8.5 8.5 0 1 1 2 8M4 4v6h6',code:'m7 6-6 6 6 6m10-12 6 6-6 6M14 4l-4 16',expand:'M3 9V3h6M15 3h6v6M3 15v6h6m6 0h6v-6',edit:'m15 5 4 4M4 20l5-1L21 7a2 2 0 0 0 0-3l-1-1a2 2 0 0 0-3 0L5 15Z',screen:'M3 4h18v13H3ZM8 21h8m-4-4v4'};
        function icon(name){const i=el('svg',{viewBox:'0 0 24 24',width:19,height:19,fill:'none',stroke:'currentColor','stroke-width':1.75,'stroke-linecap':'round','stroke-linejoin':'round','aria-hidden':true});i.append(el('path',{d:icons[name]}));return i}
        function btn(label,cls,handler){let b=mk('button',cls,label);b.type='button';b.onclick=handler;return b}
        const owns=(obj,k)=>Object.prototype.hasOwnProperty.call(obj,k);
        const design=JSON.parse(new TextDecoder().decode(Uint8Array.from(atob($('#snapshot').textContent),c=>c.charCodeAt(0))));
        const state={values:new Map(),result:''};
        const stage=$('#screen'), spec=()=>design, current=()=>state, get=id=>state.values.get(id);
        let closePopup=null;
        function showModal(owner,menu=false){
         if(closePopup)closePopup();
         const mask=mk('div','dialogLayer'),modal=mk('div',menu?'popup popmenu':'popup');
         modal.role='dialog';modal.setAttribute('aria-modal','true');mask.append(modal);
         const roots=[...stage.children,$('.toolbar')];roots.forEach(n=>n.inert=true);stage.append(mask);
         function close(){mask.remove();roots.forEach(n=>n.inert=false);closePopup=null;if(owner.isConnected)owner.focus({preventScroll:true})}
         closePopup=close;mask.onclick=e=>{if(e.target===mask)close()};
         mask.onkeydown=e=>{const b=[...modal.querySelectorAll('button')];if(e.key==='Tab'){
         if(e.target===b[0]&&e.shiftKey){e.preventDefault();b.at(-1).focus()}
         else if(e.target===b.at(-1)&&!e.shiftKey){e.preventDefault();b[0].focus()}}};
         return {modal,close}
        }
        document.addEventListener('keydown',e=>{if(closePopup&&e.key==='Escape'){e.preventDefault();closePopup()}});
        function confirm(owner,d){
         const {modal,close}=showModal(owner);if(owner.dataset.sheet==='true')modal.classList.add('sheet');
         modal.setAttribute('aria-label',d.title);modal.append(mk('h3','',d.title),mk('p','',d.body));
         const buttons=mk('div','popActions'),cancel=btn('Cancel','cancel',close);
         buttons.append(cancel,btn(d.confirm,'primary',()=>{current().result="Demo · "+d.result;close();feedback()}));modal.append(buttons);cancel.focus({preventScroll:true})
        }
        function feedback(){
         stage.querySelector('.notice')?.remove();
         if(current().result){const msg=mk('div','notice');msg.role='status';msg.append(icon('tick'),mk('span','',current().result));stage.append(msg)}
        }
        function set(id,value){current().values.set(id,value);current().result='';feedback()}
        function refreshToggle(id){
         render();
         stage.querySelector('[data-id="'+id+'"]')?.querySelector('input')?.focus({preventScroll:true});
         stage.querySelector('[data-id="'+id+'"][role=switch]')?.focus({preventScroll:true})
        }
        function renderWaves(){
         for(const sample of stage.querySelectorAll('[data-reading]')){
          sample.style.fontSize=(14+get(sample.dataset.reading)*.12)+'px';
          sample.style.lineHeight=1.2+get(sample.dataset.spacing)*.008
         }
         for(const graph of stage.querySelectorAll('.wave')){
         const t=get(graph.dataset.intensity)/100,spatial=get(graph.dataset.enabled);
         for(let j=0;j<graph.children.length;j++){
         const pos=(j-49)/49;
         const h=1.1+Math.pow(Math.max(0,1-Math.abs(pos)),.57)*(spatial?1:.55)*(7+Math.sin(j*.23+.36)**2*18+Math.sin(j*1.683)**2*17)*t;
         const line=graph.children[j];line.setAttribute('y1',35-h);line.setAttribute('y2',35+h);line.setAttribute('opacity',.3+(1-Math.abs(pos))*.7)
         }
         }
        }
        function artwork(name){
         const art=el('svg',{viewBox:'0 0 240 220',class:'art','aria-hidden':'true',fill:'none',stroke:'currentColor','stroke-width':'1.5'});
         const group=el('g',{transform:'translate(120 110) rotate(-24)'});art.append(group);
         for(let i=0;i<48;i++){
         const a=i*Math.PI/24,x=Math.cos(a),y=Math.sin(a);
         if(name==='orbit')group.append(el('ellipse',{rx:47,ry:25,transform:'translate('+(x*69)+' '+(y*44)+') rotate('+(a*180/Math.PI+27)+')'}));
         if(name==='spiral')group.append(el('ellipse',{rx:84-i*.85,ry:33+i*.32,transform:'translate(0 '+((i-24)*2.4)+') rotate('+(i*2)+')'}));
         if(name==='prism')group.append(el('path',{d:'M-77 -30 28 -48 77 30 -26 48Z',transform:'translate(0 '+((i-24)*2.3)+') rotate('+(i*1.2-24)+')'}))
         }
         return art
        }
        function render(){
         if(closePopup)closePopup();
         const s=spec();stage.replaceChildren();
         const web=s.elements.some(e=>e.type==='hero');
         stage.dataset.theme=s.theme;stage.className='surface'+(web?' web':'');
         const heading=mk('div','headingWrap'),title=mk('div','titlerow'),badge=mk('div','badge','Demo');badge.prepend(icon('screen'));title.append(mk('h3','',s.title),badge);heading.append(title);stage.append(heading);
         for(const e of s.elements){
         if(e.when&&![].concat(e.when).every(rule=>get(rule.source)===rule.equals))continue;
         const val=get(e.id);let item;
         if(e.type==='reading'){
         item=mk('p','',e.body);item.dataset.reading=e.size;item.dataset.spacing=e.spacing
         }else if(e.type==='waveform'){
         item=el('svg',{viewBox:'0 0 500 70',class:'wave','aria-hidden':'true',preserveAspectRatio:'none','data-intensity':e.level,'data-enabled':e.enabled});
         for(let i=0;i<99;i++)item.append(el('line',{x1:5+i*5,x2:5+i*5,stroke:'currentColor','stroke-width':2.7,'stroke-linecap':'round'}))
         }else if(e.type==='switch'){
         item=btn('','row',()=>{set(e.id,!get(e.id));refreshToggle(e.id)});item.role='switch';item.setAttribute('aria-checked',val);item.append(mk('span','',e.label),mk('span','track'))
         }else if(e.type==='slider'){
         item=mk('label','row slider');let input=mk('input'),out=mk('output');
         input.type='range';input.min=0;input.max=100;input.value=val;input.setAttribute('aria-label',e.label);
         const paint=()=>{out.textContent=input.value+'%';input.style.setProperty('--pc',out.textContent);input.setAttribute('aria-valuetext',out.textContent)};
         input.oninput=()=>{set(e.id,Number(input.value));paint();renderWaves()};paint();item.append(mk('span','',e.label),input,out)
         }else if(e.type==='menu'){
         item=mk('div','row pickerRow');
         const open=btn(val,'choice',()=>{const {modal,close}=showModal(open,true);modal.setAttribute('aria-label',e.label);
         for(const opt of e.options){
         const b=btn(opt,'opt'+(opt===val?' selected':''),()=>{set(e.id,opt);close();render();stage.querySelector('[data-id="'+e.id+'"] .choice').focus({preventScroll:true})});
         if(opt===val)b.append(icon('tick'));modal.append(b)
         }
         modal.querySelector('.selected').focus({preventScroll:true})});
         open.setAttribute('aria-label',e.label+', '+val);open.setAttribute('aria-haspopup','dialog');open.append(icon('down'));item.append(mk('span','',e.label),open)
         }else if(e.type==='tabs'){
         const choices=mk('div','choices');choices.role='group';choices.setAttribute('aria-label',e.label);
         for(const [i,opt] of e.options.entries()){
         const b=btn(opt,'',()=>{set(e.id,opt);render();stage.querySelector('[data-id="'+e.id+'"]').querySelectorAll('button')[i].focus({preventScroll:true})});
         b.setAttribute('aria-pressed',opt===val);choices.append(b)
         }
         if(web){choices.dataset.id=e.id;heading.append(choices);continue}
         item=mk('div','row pickerRow');item.append(mk('span','',e.label),choices)
         }else if(e.type==='hero'){
         item=mk('div','hero');const txt=mk('div');txt.append(mk('h3','',e.heading),mk('p','',e.body));item.append(txt,artwork(e.art))
         }else if(e.type==='placeholder'){
         item=mk('div','row');item.append(mk('span','',e.label),mk('span','','••••••'))
         }else if(e.type==='checkbox'||e.type==='field'){
         item=mk('label','row');const input=mk('input');
         if(e.type==='field'){input.type='text';input.maxLength=80;input.autocomplete='off';input.placeholder='Sample only';input.value=val;input.oninput=()=>set(e.id,input.value)}
         else {input.type='checkbox';input.checked=val;input.onchange=()=>{set(e.id,input.checked);refreshToggle(e.id)}}
         item.append(mk('span','',e.label),input)
         }else if(e.type==='section'){
         item=mk('section');item.append(mk('h3','',e.heading),mk('p','',e.body))
         }else if(e.type==='divider'){item=mk('hr')
         }else if(e.type==='button'||e.type==='sheet'){
         item=btn(e.label,'primary',()=>confirm(item,s.dialogs.find(d=>d.id===e.dialog)));if(web)item.append(icon('right'))
         }else item=mk('p','',e.body);
         item.dataset.sheet=e.type==="sheet";item.dataset.id=e.id;stage.append(item)
         }
         feedback();renderWaves();
        }
        $('#reset').onclick=()=>{for(const e of spec().elements)if(owns(e,'initial'))current().values.set(e.id,e.initial);current().result='';render()};
        $('#reset').click();
    """.trimIndent()

    fun compose(json: String): String = """
        import androidx.compose.foundation.Canvas
        import androidx.compose.foundation.horizontalScroll
        import androidx.compose.foundation.layout.*
        import androidx.compose.foundation.rememberScrollState
        import androidx.compose.foundation.verticalScroll
        import androidx.compose.material3.*
        import androidx.compose.runtime.*
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.geometry.Offset
        import androidx.compose.ui.graphics.drawscope.Stroke
        import androidx.compose.ui.graphics.drawscope.rotate
        import androidx.compose.ui.unit.dp
        import androidx.compose.ui.unit.sp
        import java.util.Base64
        import kotlin.math.sin
        import org.json.JSONObject

        @OptIn(ExperimentalMaterial3Api::class)
        @Composable
        fun NexusDemo() {
            val doc = remember { JSONObject(String(Base64.getDecoder().decode("@SNAPSHOT@"), Charsets.UTF_8)) }
            val elements = doc.getJSONArray("elements")
            val dialogs = doc.getJSONArray("dialogs")
            val state = remember { mutableStateMapOf<String, String>() }
            fun value(id: String): String = state[id] ?: (0 until elements.length())
                .map { elements.getJSONObject(it) }.first { it.getString("id") == id }.optString("initial")
            var popup by remember { mutableStateOf<JSONObject?>(null) }
            var sheet by remember { mutableStateOf(false) }
            var result by remember { mutableStateOf("") }
            var menu by remember { mutableStateOf("") }
            val accent = MaterialTheme.colorScheme.primary
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Interactive demo", color = accent)
                Text(doc.getString("title"), style = MaterialTheme.typography.headlineMedium)
                for (i in 0 until elements.length()) {
                    val e = elements.getJSONObject(i)
                    val rules = e.optJSONArray("when")
                    if (rules != null && (0 until rules.length()).any {
                        val rule = rules.getJSONObject(it)
                        value(rule.getString("source")) != rule.get("equals").toString()
                    }) continue
                    val show = e.optJSONObject("when")
                    if (show != null && value(show.getString("source")) != show.get("equals").toString()) continue
                    val id = e.getString("id")
                    val label = e.optString("label")
                    val type = e.getString("type")
                    fun update(v: String) { state[id] = v; result = "" }
                    key(id) {
                        when (type) {
                            "switch", "checkbox" -> Row {
                                Text(label, Modifier.weight(1f))
                                if (type == "switch") Switch(value(id).toBoolean(), { update(it.toString()) })
                                else Checkbox(value(id).toBoolean(), { update(it.toString()) })
                            }
                            "placeholder" -> OutlinedTextField("••••••", {}, enabled = false, readOnly = true, label = { Text(label) })
                            "field" -> OutlinedTextField(value(id), { update(it.take(80)) }, label = { Text(label) })
                            "reading" -> {
                                val size = 14f + value(e.getString("size")).toFloat() * 0.12f
                                val spacing = 1.2f + value(e.getString("spacing")).toFloat() * 0.008f
                                Text(e.getString("body"), fontSize = size.sp, lineHeight = (size * spacing).sp)
                            }
                            "slider" -> {
                                Text(label + "  " + value(id) + "%")
                                Slider(value(id).toFloat(), { update(it.toInt().toString()) }, valueRange = 0f..100f)
                            }
                            "menu", "tabs" -> {
                                val options = e.getJSONArray("options")
                                Text(label)
                                if (type == "tabs") Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    for (j in 0 until options.length()) {
                                        val option = options.getString(j)
                                        FilterChip(value(id) == option, { update(option) }, { Text(option) })
                                    }
                                } else Box {
                                    OutlinedButton(onClick = { menu = id }) { Text(value(id)) }
                                    DropdownMenu(expanded = menu == id, onDismissRequest = { menu = "" }) {
                                        for (j in 0 until options.length()) {
                                            val option = options.getString(j)
                                            DropdownMenuItem(text = { Text(option) }, onClick = { update(option); menu = "" })
                                        }
                                    }
                                }
                            }
                            "button", "sheet" -> Button(onClick = {
                                sheet = type == "sheet"
                                popup = (0 until dialogs.length()).map { dialogs.getJSONObject(it) }
                                    .first { it.getString("id") == e.getString("dialog") }
                            }) { Text(label) }
                            "divider" -> HorizontalDivider()
                            "waveform" -> {
                                val volume = value(e.getString("level")).toFloat() / 100
                                val enabled = value(e.getString("enabled")).toBoolean()
                                Canvas(Modifier.fillMaxWidth().height(70.dp)) {
                                    repeat(70) { n ->
                                        val x = (n + .5f) * size.width / 70
                                        val h = (1f + sin(n * .42f)) * size.height * volume * (if (enabled) .23f else .11f)
                                        drawLine(accent, Offset(x, center.y - h), Offset(x, center.y + h), 2.dp.toPx())
                                    }
                                }
                            }
                            else -> {
                                if (e.has("heading")) Text(e.getString("heading"), style = MaterialTheme.typography.headlineSmall)
                                Text(e.getString("body"))
                                if (type == "hero") Canvas(Modifier.fillMaxWidth().height(160.dp)) {
                                    repeat(24) { n -> rotate(n * 7.5f) {
                                        drawOval(accent, Offset(center.x - 60.dp.toPx(), center.y - 30.dp.toPx()), androidx.compose.ui.geometry.Size(120.dp.toPx(), 60.dp.toPx()), style = Stroke(2f))
                                    } }
                                }
                            }
                        }
                    }
                }
                if (result.isNotBlank()) Text("Demo · " + result)
                TextButton(onClick = { state.clear(); result = ""; menu = "" }) { Text("Reset") }
            }
            popup?.let { d ->
                val buttons: @Composable () -> Unit = {
                    TextButton(onClick = { popup = null }) { Text("Cancel") }
                    Button(onClick = { result = d.getString("result"); popup = null }) { Text(d.getString("confirm")) }
                }
                if (sheet) ModalBottomSheet(onDismissRequest = { popup = null }) {
                    Column(Modifier.padding(18.dp)) { Text(d.getString("title")); Text(d.getString("body")); buttons() }
                } else AlertDialog(onDismissRequest = { popup = null }, title = { Text(d.getString("title")) },
                    text = { Text(d.getString("body")) }, confirmButton = buttons)
            }
        }
    """.trimIndent().replace("@SNAPSHOT@", bytes(json)) + "\n"
}
