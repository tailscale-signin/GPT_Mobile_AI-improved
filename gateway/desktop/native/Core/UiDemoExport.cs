using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Gateway.Desktop.Core;

internal static class UiDemoExport
{
    // Only the installed runtime is executable. Pass the reviewed definition as inert
    // UTF-8 data. Do not export the user's temporary choices, field text or chat context.
    public static string Html(JsonObject spec)
    {
        string code = Runtime.Replace("\r\n", "\n");
        string hash = Convert.ToBase64String(SHA256.HashData(Encoding.UTF8.GetBytes(code)));
        string data = Convert.ToBase64String(Encoding.UTF8.GetBytes(spec.ToJsonString()));
        return Header.Replace("@HASH@", hash).Replace("@DATA@", data) + code + "</script></body></html>";
    }

    private const string Header = """
        <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action 'none'; script-src 'sha256-@HASH@'; style-src 'unsafe-inline'">
        <title>Nexus AI · Local demo</title><style>
        :root{font:16px/1.5 system-ui;color-scheme:dark;background:#040a0e;color:#edfafa;--accent:#8ee8dd}
        *{box-sizing:border-box}body{max-width:880px;margin:auto;padding:clamp(16px,5vw,48px);overflow-wrap:anywhere}
        main,dialog{background:#102128;color:inherit;border:1px solid var(--accent);border-radius:24px;padding:clamp(15px,4vw,34px)}
        button,select,input{accent-color:var(--accent);font:inherit;padding:9px;min-height:44px;border:none;border-radius:12px;max-width:100%}
        button{background:var(--accent);color:#081017;cursor:pointer;margin:6px 8px 6px 0;padding:10px 18px}
        [aria-pressed=false]{background:#2c404a;color:white}input{vertical-align:middle}input[type=range]{width:55%}
        section{margin:13px 0}h1,h2{line-height:1.13;letter-spacing:-.04em}h2{font-size:clamp(26px,4vw,52px)}
        small{color:var(--accent)}dialog{max-width:min(90vw,420px)}dialog::backdrop{background:#0009}
        canvas{display:block;width:100%;height:90px}.paper{color-scheme:light;background:#eee9dd;color:#141414}
        .paper main,.paper dialog{background:white}output{display:block}button:focus-visible{outline:3px solid #569eff}
        </style></head><body><p>Interactive demo · No real actions</p><main id="design" data-spec="@DATA@"></main>
        <button id="reset">Reset</button><output role="status"></output><dialog></dialog><script>
        """;

    private const string Runtime = """
        "use strict";
        const root=document.querySelector("main"),popup=document.querySelector("dialog"),out=document.querySelector("output");
        const spec=JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(root.dataset.spec),c=>c.charCodeAt(0))));
        const accent=new Map([["mint","#8ee8dd"],["amber","#ffc081"],["lilac","#c7adff"],["paper","#f5a474"],["ink","#ceee93"]]).get(spec.theme);
        document.documentElement.style.setProperty("--accent",accent);
        if(spec.theme==="paper")document.documentElement.classList.add("paper");
        const add=(host,tag,value)=>{const x=document.createElement(tag);if(value!==undefined)x.textContent=value;host.append(x);return x};
        function reset(){
          root.replaceChildren();out.textContent="";add(root,"h1",spec.title);add(root,"p",spec.summary);
          const values=new Map(spec.elements.map(e=>[e.id,e.initial])),update=[];
          const render=()=>update.forEach(fn=>fn());
          for(const e of spec.elements){
            const row=add(root,"section"),set=v=>{values.set(e.id,v);out.textContent="";render()};
            if(e.when)update.push(()=>row.hidden=values.get(e.when.source)!==e.when.equals);
            if(e.type==="hero"||e.type==="section"){
              if(e.art){const art=add(row,"canvas");art.width=650;art.height=110;
                const ctx=art.getContext("2d");ctx.strokeStyle=accent;ctx.lineWidth=1.6;
                for(let i=0;i<38;i++){ctx.save();ctx.translate(40+i*15,55+Math.sin(i/6)*14);ctx.rotate(i/12);
                  ctx.beginPath();if(e.art==="prism")ctx.rect(-28,-24,56,48);else ctx.ellipse(0,0,36,e.art==="orbit"?17:30,0,0,Math.PI*2);
                  ctx.stroke();ctx.restore()}}
              add(row,"h2",e.heading);
            }
            if(e.body)add(row,"p",e.body);
            if(e.type==="divider")add(row,"hr");
            if(e.type==="waveform"){
              const a=add(row,"canvas");a.width=600;a.height=100;const ctx=a.getContext("2d");
              update.push(()=>{ctx.clearRect(0,0,600,100);ctx.fillStyle=accent;
                for(let i=0;i<100;i++){const h=2+Math.abs(Math.sin(i*1.3))*values.get(e.level)*(values.get(e.enabled)?.92:.46);
                  ctx.fillRect(i*6,50-h/2,3,h)}});
            }
            if(["switch","checkbox","field","slider"].includes(e.type)){
              const label=add(row,"label",e.label+" "),x=add(label,"input");
              x.type=e.type==="field"?"text":e.type==="slider"?"range":"checkbox";x.autocomplete="off";
              if(e.type==="switch")x.setAttribute("role","switch");
              if(x.type==="checkbox"){x.checked=e.initial;x.onchange=()=>set(x.checked)}
              else{x.value=e.initial;x.maxLength=80;x.oninput=()=>set(x.type==="range"?Number(x.value):x.value);
                if(x.type==="range"){const stat=add(label,"span");update.push(()=>stat.textContent=x.value+"%")}}
            }
            if(e.type==="menu"){
              const list=add(add(row,"label",e.label+" "),"select");
              for(const value of e.options)add(list,"option",value).value=value;
              list.value=e.initial;list.onchange=()=>set(list.value);
            }
            if(e.type==="tabs"){
              add(row,"div",e.label);
              for(const value of e.options){const b=add(row,"button",value);b.onclick=()=>set(value);
                update.push(()=>b.setAttribute("aria-pressed",String(values.get(e.id)===value)))}
            }
            if(e.type==="button"||e.type==="sheet")add(row,"button",e.label).onclick=()=>{
              const d=spec.dialogs.find(v=>v.id===e.dialog);if(!d)return;
              popup.replaceChildren();add(popup,"small","Demo only");add(popup,"h2",d.title);add(popup,"p",d.body);
              add(popup,"button","Cancel").onclick=()=>popup.close();
              add(popup,"button",d.confirm).onclick=()=>{popup.close();out.textContent=d.result};popup.showModal();
            }
          }
          render();
        }
        document.querySelector("#reset").onclick=reset;reset();
        """;
}
