using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using Microsoft.Win32;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private sealed class TurnPreview(string turn)
    {
        public PublicPreview State {get;}=new(turn);
        public string Conversation {get; set;}="";
    }
    // Each verified message object belongs to one open transcript. Reloading or switching
    // conversations creates new objects, so retained defaults cannot cross that boundary.
    private readonly System.Runtime.CompilerServices.ConditionalWeakTable<JsonObject, UiDemoChoices> demoChoices = new();
    private readonly Dictionary<string,TurnPreview> previews=[];
    private readonly Dictionary<string,string> jobTurns=[];
    private readonly Dictionary<string,(bool Follow,double Offset)> readingPositions=[];
    private readonly Dictionary<string,long> eventCursors=[];
    private readonly HashSet<string> activityGaps=[];
    private bool readingActivity, preparingSend;
    private string liveTurn="",liveConversation="",livePrompt="",liveText="",chatMode="Chat";
    private Action? updateLive,updatePreviews;
    private Func<Task>? flushComposer;
    private string? bookmarkTarget;
    private static string CID(JsonNode? conv)=>conv.Text("conversation_id","");
    private async Task OpenConversation(string id,string? bookmark=null)
    {
        if(preparingSend)return;
        int before=epoch;
        if(flushComposer!=null)await flushComposer();
        await EnsureConnected();
        if(before!=epoch)return;
        var opened=await Call("conversation-read",WithIdentity(new JsonObject{["conversation_id"]=id}));
        if(before!=epoch)return;
        openedConversation=(JsonObject)opened.Object("conversation").DeepClone();transcript=(JsonArray)opened.Array("messages").DeepClone();
        if(openedConversation.Text("active_job_kind")=="engineering")chatMode="Engineering";else chatMode="Chat";
        bookmarkTarget=bookmark;Navigate("Chat");
    }

    private bool appendingDraft;
    private const string DraftNotice = "Added to the draft. Review it before sending.";
    private async Task AppendDraft(string value)
    {
        if (appendingDraft) return;
        if (string.IsNullOrWhiteSpace(value) || value.Length > 32000)
            throw new InvalidOperationException("Choose a non-empty result up to 32,000 characters.");
        int view = epoch;
        var scope = loadedScope;
        string chat = CID(openedConversation);
        appendingDraft = true;
        try
        {
            if (sending || preparingSend) throw new InvalidOperationException("Wait for the current send to finish.");
            await EnsureConnected();
            if (view != epoch || closed) return;
            if (scope != null && scope != loadedScope || chat != CID(openedConversation))
                throw new InvalidOperationException("The active chat changed. Review the destination and try again.");
            scope = loadedScope;
            if (flushComposer != null) await flushComposer();
            if (view != epoch || closed || scope != loadedScope || chat != CID(openedConversation)) return;
            var result = await Call("draft-append", WithIdentity(new JsonObject { ["draft"] = value, ["conversation_id"] = chat }));
            if (view != epoch || closed || scope != loadedScope || chat != CID(openedConversation)) return;
            if (!result.Flag("saved")) throw new InvalidOperationException("Open Chat to check the draft before trying again.");
            Navigate("Chat");
            status.Text = DraftNotice;
        }
        finally { appendingDraft = false; }
    }
    private void AcceptActivity(JsonNode? ev, string conversation, string? liveCommand = null)
    {
        if (identity == null || ev.Text("gateway_id","") != identity.Text("gateway_id","") ||
            ev.Text("principal_id","") != identity.Text("principal_id","")) return;
        string turn=ev.Text("turn_id",""), bound=ev.Text("conversation_id","");
        if (turn.Length==0 || (liveCommand!=null && turn!=liveCommand)) return;
        if (liveCommand==null ? bound!=conversation : bound.Length>0 && conversation.Length>0 && bound!=conversation) return;
        if(!previews.TryGetValue(turn,out var model))previews[turn]=model=new(turn);
        if (bound.Length>0 && model.Conversation.Length>0 && bound!=model.Conversation) return;
        if (bound.Length>0) model.Conversation=bound;
        if(!model.State.Apply(ev))return;
        if(ev.Text("job_id","") is {Length:>0} job)jobTurns[job]=turn;
        if(previews.Count>800)previews.Remove(previews.Keys.First());
    }
    private async Task RefreshChatActivity()
    {
        string cid=CID(openedConversation);if(readingActivity||cid.Length==0||selectedPage!="Chat"||identity==null)return;
        readingActivity=true;
        try{
            bool more;do{
                var requestedScope=loadedScope;
                var result=await Call("public-activity",WithIdentity(new JsonObject{["conversation_id"]=cid,["after"]=eventCursors.GetValueOrDefault(cid)}));
                if(requestedScope!=loadedScope||cid!=CID(openedConversation)||selectedPage!="Chat")return;
                if(result.Flag("gap"))activityGaps.Add(cid);
                foreach(var ev in result.Array("items")){AcceptActivity(ev,cid);eventCursors[cid]=Math.Max(eventCursors.GetValueOrDefault(cid),(long)(ev.Number("sequence")??0));}
                more=result.Flag("has_more")&&result.Array("items").Count>0;
            }while(more);
            updatePreviews?.Invoke();
        }finally{readingActivity=false;}
    }
    private void BuildChat()
    {
        int viewEpoch=epoch;string cid=CID(openedConversation);bool engineering=openedConversation?.Text("active_job_kind")=="engineering";
        var layout=new Grid();layout.ColumnDefinitions.Add(new(){Width=new GridLength(205)});layout.ColumnDefinitions.Add(new());
        var rail=new DockPanel{Margin=new Thickness(0,0,12,0)};layout.Children.Add(rail);
        var railTop=new StackPanel();DockPanel.SetDock(railTop,Dock.Top);rail.Children.Add(railTop);
        railTop.Children.Add(Ui.Button("New chat",()=>Run(async()=>{if(flushComposer!=null)await flushComposer();openedConversation=null;transcript=[];chatMode="Chat";Navigate("Chat");}),true));
        var historySearch=Ui.Field(railTop,"Find conversations");var favorites=Ui.Toggle(railTop,"Favorites",false);
        var history=new ListBox{DisplayMemberPath="Label"};AutomationProperties.SetName(history,"Recent conversations");rail.Children.Add(history);
        int historyRequest=0;
        async Task History(){int token=++historyRequest;await EnsureConnected();var r=await Call("conversations",WithIdentity(new JsonObject{["query"]=historySearch.Text,["favorite"]=favorites.IsChecked==true}));
            if(token!=historyRequest)return;history.ItemsSource=(r["items"] as JsonArray??r.Array("conversations")).OfType<JsonObject>().Select(o=>new Choice(o.Text("title"),o)).ToList();}
        var delayHistory=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(300)};
        delayHistory.Tick+=(_,_)=>{delayHistory.Stop();Run(History);};historySearch.TextChanged+=(_,_)=>{delayHistory.Stop();delayHistory.Start();};
        favorites.Click+=(_,_)=>Run(History);
        history.SelectionChanged+=(_,_)=>{if(history.SelectedItem is Choice item)Run(()=>OpenConversation(CID(item.Value)));};
        var center=new Grid{MaxWidth=1040};Grid.SetColumn(center,1);layout.Children.Add(center);
        foreach(var height in new[]{GridLength.Auto,new GridLength(1,GridUnitType.Star),GridLength.Auto})center.RowDefinitions.Add(new(){Height=height});
        var head=Ui.Column(Ui.Text(openedConversation?.Text("title","New conversation")??"New conversation",22,bold:true));var headActions=new WrapPanel();
        var toggleHistory=Ui.Button("History",()=>{bool show=rail.Visibility!=Visibility.Visible;rail.Visibility=show?Visibility.Visible:Visibility.Collapsed;layout.ColumnDefinitions[0].Width=new GridLength(show?190:0);});
        headActions.Children.Add(toggleHistory);
        var model = new ComboBox { MaxWidth = 255, MinWidth = 122, IsEnabled = false, Margin = new Thickness(0, 0, 8, 8) };
        AutomationProperties.SetName(model, "Exact conversation model");
        headActions.Children.Add(model);
        var welcomeTitle = Ui.Text("Start a conversation", 19, bold: true);
        var welcomeHint = Ui.Text("Checking the models on this PC…", 14, "MutedBrush");
        var welcome = Ui.Card(WithIcon("\uE8BD", Ui.Column(welcomeTitle, welcomeHint, Ui.Actions(
            Ui.Button("Open models", () => Navigate("AI center")),
            Ui.Button("Browse plugins", () => Navigate("Marketplace/Plugins"))))), true);
        welcome.Padding = new Thickness(16);
        welcome.Visibility = transcript.Count == 0 && cid.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        string original=openedConversation?.Text("model","")??"";
        var draftScope = loadedScope;
        string preferredModel = original;
        bool bindingModels = false, draftReady = false;
        bool CurrentDraft() => draftReady && draftScope == loadedScope && cid == CID(openedConversation);
        void Models()
        {
            bindingModels = true;
            try
            {
                model.ItemsSource = models.Concat(original.Length > 0 ? new[] { original } : Array.Empty<string>()).Distinct().ToArray();
                if (preferredModel.Length == 0 && model.Items.Count > 0) preferredModel = (string)model.Items[0];
                // A saved model that disappeared must never silently fall back to a different engine.
                model.SelectedItem = preferredModel;
            }
            finally { bindingModels = false; }
            model.IsEnabled = CurrentDraft() && original.Length == 0 && !sending && model.Items.Count > 0;
            model.Visibility = model.Items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            welcomeTitle.Text = model.Items.Count > 0 ? "Start a conversation" : "Connect a model to chat";
            welcomeHint.Text = model.Items.Count > 0 ? "Write a message, attach text or add a plugin result to your draft."
                : "Open Models to check the server, then reconnect. Offline plugins work without a model.";
            if (model.Items.Count > 0 && model.SelectedIndex < 0)
                welcomeHint.Text = "Your previous model is unavailable. Choose a model above or reconnect.";
        }
        var modes=new ComboBox{ItemsSource=engineering?new[]{"Engineering"}:new[]{"Chat","Search","Engineering"},SelectedItem=engineering?"Engineering":chatMode};
        AutomationProperties.SetName(modes,"Conversation mode");headActions.Children.Add(modes);modes.SelectionChanged+=(_,_)=>chatMode=modes.SelectedItem?.ToString()??"Chat";
        modes.Margin = new Thickness(0, 0, 8, 8);
        headActions.Children.Add(Ui.Button("Plugins", () => Navigate("Marketplace/Installed")));
        headActions.Children.Add(Ui.Button("Tools",()=>Navigate("Tools/Add-ons / MCP")));head.Children.Add(headActions);center.Children.Add(head);
        var messages=new StackPanel{Margin=new Thickness(3,8,8,8)};
        messages.Children.Add(welcome);
        var reader=new ScrollViewer{Content=messages,VerticalScrollBarVisibility=ScrollBarVisibility.Auto};Grid.SetRow(reader,1);center.Children.Add(reader);
        var follow=new ReadingFollow(reader,()=>ReducedMotion);
        string readingKey=cid.Length==0?"new":cid;
        reader.Unloaded+=(_,_)=>{readingPositions[readingKey]=(follow.Following,reader.VerticalOffset);delayHistory.Stop();};
        var previewViews=new Dictionary<string,(Expander Exp,StackPanel Body,ActivityText Brief,StackPanel Sources)>();
        var rendered=new Dictionary<string,FrameworkElement>();var previousRefresh=new Dictionary<string,DateTime>();
        void Slot(string turn){
            if(turn.Length==0 || previewViews.ContainsKey(turn))return;
            var brief=new ActivityText(()=>ReducedMotion);
            AutomationProperties.SetLiveSetting(brief,AutomationLiveSetting.Polite);
            var body=new StackPanel();var sources=new StackPanel();
            var exp=new Expander{Header=brief,Content=body,Visibility=Visibility.Collapsed,HorizontalContentAlignment=HorizontalAlignment.Stretch};
            AutomationProperties.SetName(exp,"Public activity · expand details");
            messages.Children.Add(exp);messages.Children.Add(sources);previewViews[turn]=(exp,body,brief,sources);
        }
        string activeEngineeringTurn=openedConversation?.Text("active_job_id","")??"";
        void Redraw(){
            foreach(var (turn,slot) in previewViews){
                if(!previews.TryGetValue(jobTurns.GetValueOrDefault(turn,turn),out var state))continue;
                bool active=!state.State.FinalStarted && (turn==liveTurn || turn==openedConversation?.Text("command_id") || turn==activeEngineeringTurn);
                slot.Brief.SetActive(active && (engineering || chatMode=="Engineering"));
                if(active)state.State.Summarize(DateTimeOffset.Now.ToUnixTimeMilliseconds()/1000d);
                var lines=state.State.Lines;
                string text=string.Join("\n",lines.TakeLast(PublicPreview.CollapsedLines).Select(a=>a.Text));
                if(lines.Count==0)continue;
                slot.Exp.Visibility=Visibility.Visible;
                if(lines[^1].Kind is "correction" or "blocker" or "recovery" || ReducedMotion || !previousRefresh.TryGetValue(turn,out var last) || (DateTime.UtcNow-last).TotalMilliseconds>=PublicPreview.ChangeIntervalMs){
                    if(slot.Exp.Tag?.ToString()!=text || ReducedMotion){slot.Brief.Present(text);slot.Exp.Tag=text;previousRefresh[turn]=DateTime.UtcNow;}}
                var displayed=(state.State.Cursor, lines.Count, lines[^1].Time);
                if(!Equals(slot.Body.Tag, displayed)){
                    slot.Body.Children.Clear();
                    slot.Sources.Children.Clear();
                    var shownSources=new HashSet<string>();
                    foreach(var line in lines){
                        var item=Ui.Column(Ui.Text(line.Text,13,line.Kind is "summary" or "correction" ? "SecondaryBrush":"MutedBrush"));
                        if (line.EvidenceId!=null)
                            item.Children.Add(Ui.Text($"Revision {line.Revision} · Evidence {line.EvidenceId}",12,"MutedBrush"));
                        slot.Body.Children.Add(item);
                        foreach (var source in line.Sources ?? Array.Empty<PublicPreview.Source>())
                            if(shownSources.Add(source.Url))
                                slot.Sources.Children.Add(Ui.Button($"[{shownSources.Count}] {source.Title}",()=>OpenWeb(source.Url)));
                    }
                    slot.Body.Tag=displayed;
                }
            }
        }
        var designs = new Dictionary<int, UiDemo>();
        var composer=Editor("Your message","",48);composer.MaxHeight=118;composer.MaxLength=32000;
        foreach(var m in transcript.OfType<JsonObject>()){
            bool user=m.Text("role")=="user";string turn=m.Text("turn_id",m.Text("command_id",""));
            if(!user)Slot(turn);
            string content=m.Text("content","");
            var design = UiDemo.Read(m);
            if (design != null)
            {
                if (demoChoices.TryGetValue(m, out var saved)) { saved.Apply(design); demoChoices.Remove(m); }
                designs[design.Number] = design;
            }
            var prior = design != null ? designs.GetValueOrDefault(design.Parent) : null;
            string readable = design?.Summary(content) ?? content;
            if (design == null && !user && m["ui_demo"] is JsonObject)
                readable = AnswerVisual.Preview(content, "Interactive preview unavailable. Ask for a revised design.");
            var block=Ui.Column(Ui.Text(user?"You":"Assistant",12,user?"MutedBrush":"PrimaryBrush",true),
                ConversationReading.Message(design == null ? readable : content, OpenWeb, !user, design, prior));
            var actions=new WrapPanel();actions.Children.Add(Ui.Button("Copy",()=>Clipboard.SetText(readable)));
            if (design != null)
            {
                actions.Children.Add(Ui.Button("Revise", () =>
                {
                    if (composer.IsReadOnly || sending || preparingSend) return;
                    composer.Text = $"Revise design {design.Number}: " + composer.Text;
                    composer.CaretIndex = composer.Text.Length;
                    composer.Focus();
                }));
            }
            actions.Children.Add(Ui.Button("Save message",()=>Run(async()=>{await Call("bookmark",WithIdentity(new JsonObject{["conversation_id"]=cid,["message_id"]=m.Text("message_id"),["saved"]=true}));status.Text="Message bookmarked.";})));
            if(!user)actions.Children.Add(Ui.Button("Use in Analysis",()=>{selectedAssistant=readable;Navigate("Tools/Analysis");}));block.Children.Add(actions);
            messages.Children.Add(block);rendered[m.Text("message_id")]=block;
        }
        if(engineering && activeEngineeringTurn.Length>0){string turn=openedConversation!.Text("active_command_id",activeEngineeringTurn);
            Slot(turn);activeEngineeringTurn=turn;}
        composer.AcceptsTab=false;
        var sendBar=new WrapPanel();var hint=Ui.Text("",12,"MutedBrush");
        var bottom=Ui.Card(Ui.Column(composer,sendBar,hint));bottom.Padding=new Thickness(12);bottom.Margin=new Thickness(0);Grid.SetRow(bottom,2);center.Children.Add(bottom);
        TextBox? stream=null;string shownTurn="";int lastLines=0;
        void Live(){
            if(liveTurn.Length==0 || liveConversation!=cid || epoch!=viewEpoch)return;
            welcome.Visibility = Visibility.Collapsed;
            if(shownTurn!=liveTurn){shownTurn=liveTurn;messages.Children.Add(Ui.Text("You",12,"MutedBrush",true));messages.Children.Add(ConversationReading.Message(livePrompt,OpenWeb, false));Slot(liveTurn);
                messages.Children.Add(Ui.Text("Assistant",12,"PrimaryBrush",true));
                stream=new TextBox{IsReadOnly=true,AcceptsReturn=true,TextWrapping=TextWrapping.Wrap,BorderThickness=new Thickness(0),Background=Ui.Brush("CanvasBrush"),MinHeight=26};
                AutomationProperties.SetName(stream,"Assistant response");messages.Children.Add(stream);}
            if(stream!=null){
                string display = AnswerVisual.Preview(liveText);
                if (display.StartsWith(stream.Text, StringComparison.Ordinal)) stream.AppendText(display[stream.Text.Length..]);
                else stream.Text = display;
                stream.Dispatcher.BeginInvoke(DispatcherPriority.Loaded,new Action(()=>{int n=Math.Max(1,stream.LineCount);if(n>lastLines){follow.Added(n-lastLines);lastLines=n;}}));}
            Redraw();
        }
        updateLive=Live;updatePreviews=Redraw;Redraw();Live();
        composer.IsReadOnly = true;
        var previousFlush = flushComposer;
        var saveTimer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(650)};bool dirty=false;long edit=0;
        Task priorSave=Task.CompletedTask;
        async Task Save()
        {
            saveTimer.Stop();
            while (!priorSave.IsCompleted) await priorSave;
            if (!dirty || !CurrentDraft() || sending || preparingSend || draft["pending"] != null) return;
            string value = composer.Text, exact = preferredModel;
            long version = edit;
            dirty = false;
            async Task Write()
            {
                try
                {
                    await Call("draft-save", WithIdentity(new JsonObject { ["draft"] = value, ["model"] = exact, ["conversation_id"] = cid }));
                    if (CurrentDraft() && version == edit && viewEpoch == epoch)
                    {
                        draft["draft"] = value;
                        draft["model"] = exact;
                        hint.Text = "Draft saved";
                    }
                }
                catch { if (version == edit) dirty = true; throw; }
            }
            priorSave = Write();
            await priorSave;
        }
        flushComposer=Save;saveTimer.Tick+=(_,_)=>Run(Save);
        void Changed()
        {
            if (!CurrentDraft()) return;
            dirty = true; edit++; saveTimer.Stop(); saveTimer.Start();
        }
        composer.TextChanged += (_, _) => Changed();
        model.SelectionChanged += (_, _) =>
        {
            if (bindingModels || !CurrentDraft() || original.Length > 0 || model.SelectedItem is not string selected) return;
            preferredModel = selected;
            welcomeHint.Text = "Write a message, attach text or add a plugin result to your draft.";
            Changed();
        };
        composer.Unloaded+=(_,_)=>{saveTimer.Stop();if(dirty&&!sending)Run(Save);};
        Button? send=null;
        bool searchReady=false;
        async Task Availability(){
            bool search=modes.SelectedItem?.ToString()=="Search";searchReady=false;
            if(!search){if(send!=null)send.IsEnabled=!sending;return;}
            if(send!=null)send.IsEnabled=false;hint.Text="Checking web search…";
            try{
                await EnsureConnected();var result=await Call("search-availability",WithIdentity());
                if(epoch!=viewEpoch || modes.SelectedItem?.ToString()!="Search")return;
                searchReady=result.Flag("available");
                hint.Text=searchReady?"Web search · "+result.Text("engine"):"Web search unavailable. Open Tools to configure a search service.";
            }catch(Exception error){if(epoch==viewEpoch)hint.Text=error.Message;}
            finally{if(send!=null && modes.SelectedItem?.ToString()=="Search")send.IsEnabled=searchReady&&!sending;}
        }
        modes.SelectionChanged+=(_,_)=>Run(Availability);
        async Task Send(){
            if(sending||preparingSend||!CurrentDraft())return;
            long sendingEdit = edit;
            string prompt=composer.Text,selected=model.SelectedItem?.ToString()??"",mode=modes.SelectedItem?.ToString()??"Chat";
            if(mode=="Search"&&!searchReady){hint.Text="Open Tools to configure Web search.";return;}
            if(string.IsNullOrWhiteSpace(prompt)||string.IsNullOrWhiteSpace(selected))throw new InvalidOperationException("Choose a model and enter a message.");
            await Save();if(sending||preparingSend||epoch!=viewEpoch||!CurrentDraft()||sendingEdit!=edit)return;
            preparingSend=true;if(send!=null)send.IsEnabled=false;
            try{
                await EnsureConnected();
                if (epoch != viewEpoch || !CurrentDraft() || sendingEdit != edit || mode != modes.SelectedItem?.ToString()) return;
                if(draft["pending"]!=null)throw new InvalidOperationException("Check the original send first.");
                string turn="desktop-"+Guid.NewGuid().ToString("N");var args=WithIdentity(new JsonObject{["command_id"]=turn,["model"]=selected,["prompt"]=prompt,["mode"]=mode});
                if(cid.Length>0)args["conversation_id"]=cid;
                if(mode=="Engineering"){await StartEngineering(args,engineering?openedConversation:null);return;}
                if(engineering)throw new InvalidOperationException("Continue this conversation in Engineering.");
                sending=true;preparingSend=false;detachSafe=false;composer.IsReadOnly=true;model.IsEnabled=false;modes.IsEnabled=false;
                liveTurn=turn;liveConversation=cid;liveText="";livePrompt=prompt;Live();
                var scope = loadedScope;
                var choices = designs.ToDictionary(d => d.Key, d => new UiDemoChoices(d.Value));
                var receipt=await bridge.Call("chat-send",args,(kind,value)=>{
                    if(closed)return;
                    if(kind=="accepted"){detachSafe=value.Flag("detach_safe");status.Text="Gateway accepted the request.";activeJobForStop=value.Text("job_id","");}
                    else if(kind=="activity"){AcceptActivity(value,cid,turn);updatePreviews?.Invoke();}
                    else if(kind=="delta"){liveText+=value?.ToString();updateLive?.Invoke();}
                });
                var opened=await Call("conversation-read",WithIdentity(new JsonObject{["conversation_id"]=receipt.Text("conversation_id")}));
                if (scope != null && scope == loadedScope && cid.Length > 0 && cid == CID(openedConversation) && cid == CID(opened.Object("conversation")))
                {
                    foreach (var reply in opened.Array("messages").OfType<JsonObject>())
                        if (reply.Text("turn_id") == turn && reply["ui_demo"].Flag("carry_choices") &&
                            UiDemo.Read(reply) is { } revision && choices.TryGetValue(revision.Parent, out var selectedChoices))
                            demoChoices.Add(reply, selectedChoices);
                }
                draft=[];dirty=false;saveTimer.Stop();
                if(CID(openedConversation)==cid){openedConversation=opened.Object("conversation");transcript=opened.Array("messages");if(selectedPage=="Chat")Navigate("Chat");}
                status.Text="Response saved.";
            }catch{identity=null;throw;}
            finally{preparingSend=false;sending=false;activeJobForStop="";liveTurn="";composer.IsReadOnly=false;model.IsEnabled=original.Length==0;modes.IsEnabled=true;if(send!=null)send.IsEnabled=true;}
        }
        send=Ui.Button("Send",()=>Run(Send),true);sendBar.Children.Add(send);
        composer.PreviewKeyDown+=(_,e)=>{if(e.Key==Key.Enter && (Keyboard.Modifiers==ModifierKeys.Control||preferences.Flag("enterSend")&&Keyboard.Modifiers==ModifierKeys.None)){e.Handled=true;Run(Send);}};
        sendBar.Children.Add(Ui.Button("Attach text",()=>Run(async()=>{if(!CurrentDraft()||composer.IsReadOnly)return;var f=new OpenFileDialog{Filter="Text or Markdown|*.txt;*.md;*.csv;*.json"};if(f.ShowDialog(this)!=true)return;
            if(new FileInfo(f.FileName).Length>30000)throw new InvalidOperationException("Choose a text file under 30 KB.");
            string add="\n"+System.IO.Path.GetFileName(f.FileName)+"\n"+await File.ReadAllTextAsync(f.FileName);
            if(composer.Text.Length+add.Length>32000)throw new InvalidOperationException("The attachment exceeds the remaining message length.");composer.AppendText(add);})));
        sendBar.Children.Add(Ui.Button("Latest",follow.Jump));
        sendBar.Children.Add(Ui.Button("Check send",()=>Run(async()=>{var r=await Call("chat-reconcile");
            if(r["opened"] is JsonObject o){openedConversation=o.Object("conversation");transcript=o.Array("messages");draft=[];Navigate("Chat");}else ShowDetails("Original send",r);})));
        sendBar.Children.Add(Ui.Button("Reconnect", () => Run(async () =>
        {
            await Save();
            await EnsureConnected(true);
            if (epoch != viewEpoch) return;
            if (!CurrentDraft()) { Navigate("Chat"); return; }
            Models();
            hint.Text = model.SelectedIndex >= 0 ? "Reconnected" : "Choose an available model to send.";
            await RefreshChatActivity();
        })));
        var stop=Ui.Button("Stop",()=>Run(async()=>{if(activeJobForStop.Length>0&&Confirm("Request cancellation of this response?")){
            await Call("job-cancel",WithIdentity(new JsonObject{["job_id"]=activeJobForStop}));status.Text="Cancellation requested.";}}));
        stop.Visibility=Visibility.Collapsed;sendBar.Children.Add(stop);
        updateLive=()=>{Live();stop.Visibility=activeJobForStop.Length==0?Visibility.Collapsed:Visibility.Visible;};
        layout.SizeChanged+=(_,_)=>{bool wide=layout.ActualWidth>=800;rail.Visibility=wide?Visibility.Visible:Visibility.Collapsed;layout.ColumnDefinitions[0].Width=new GridLength(wide?205:0);};
        FillWindow(layout);
        reader.Loaded+=(_,_)=>{if(bookmarkTarget is {} id && rendered.TryGetValue(id,out var node)){follow.Restore(false,0);node.BringIntoView();bookmarkTarget=null;}
            else if(welcome.Visibility == Visibility.Visible) reader.ScrollToTop();
            else if(readingPositions.TryGetValue(readingKey,out var saved))follow.Restore(saved.Follow,saved.Offset);else follow.Jump();};
        Run(async()=>{
            if (previousFlush != null) await previousFlush();
            previousFlush = null;
            await EnsureConnected();
            if (epoch != viewEpoch) return;
            draftScope = loadedScope;
            var stored = await Call("draft-context", WithIdentity(new JsonObject { ["conversation_id"] = cid }));
            if (epoch != viewEpoch || draftScope != loadedScope || cid != CID(openedConversation)) return;
            draft = stored;
            composer.Text = stored.Text("draft", "");
            if (original.Length == 0) preferredModel = stored.Text("model", "");
            draftReady = true;
            composer.IsReadOnly = sending;
            Models();
            await Availability();
            await History();await RefreshChatActivity();if(activityGaps.Contains(cid))hint.Text="Earlier public activity is outside retention.";});
    }
    private string activeJobForStop="";
}
