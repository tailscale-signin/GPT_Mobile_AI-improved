using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Controls;
using Gateway.Desktop.Core;
using Microsoft.Win32;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private string PreferencesPath => System.IO.Path.Combine(root,"data","desktop-appearance.json");
    private bool allowWindowExit;
    private JobControlHistory? jobHistory;
    private bool JobHistoryReady => jobHistory?.Writable == true;
    private void ReadPreferences()
    {
        jobHistory=JobControlHistory.Open(PreferencesPath);
        if(!jobHistory.Writable)return;
        preferences=jobHistory.Preferences;
        pins.Clear();removedJobs.Clear();jobCancellationRequests.Clear();
        foreach(var id in preferences.Array("pins").Take(128))if(id!=null)pins.Add(id.ToString());
        foreach(var key in preferences.Array("removedJobs"))if(key is JsonValue value && value.ToString().Length==64)removedJobs.Add(value.ToString());
        foreach(var item in preferences.Object("jobCancellationRequests"))
            if(item.Key.Length==64 && item.Value is JsonObject request && Guid.TryParse(request.Text("command_id", ""),out _) && request["target"] is JsonObject)
                jobCancellationRequests[item.Key]=(JsonObject)request.DeepClone();
        var app=(App)Application.Current;
        app.Appearance=preferences.Text("theme","Midnight");
        app.CustomAccent=preferences.Text("accent","");
        app.Translucent=preferences.Flag("translucent");
        app.ApplyContrast();
    }
    private void SavePreferences()
    {
        if(!JobHistoryReady)throw new InvalidOperationException(jobHistory?.Error ?? "Saved cancellation history is unavailable.");
        preferences["pins"]=new JsonArray(pins.Take(128).Select(id=>(JsonNode?)JsonValue.Create(id)).ToArray());
        preferences["removedJobs"]=new JsonArray(removedJobs.Select(key=>(JsonNode?)JsonValue.Create(key)).ToArray());
        preferences["jobCancellationRequests"]=new JsonObject(jobCancellationRequests.Select(item=>new KeyValuePair<string,JsonNode?>(item.Key,item.Value.DeepClone())));
        jobHistory!.Save(preferences);
    }
    private void ReloadJobHistory()
    {
        if(JobHistoryReady || jobControlBusy)return;
        ReadPreferences();Navigate(route);
        status.Text=JobHistoryReady ? "Saved cancellation history reloaded." : jobHistory!.Error;
    }
    private void BuildCategory()
    {
        if(!JobHistoryReady)page.Children.Add(Card("Saved history needs attention",Ui.Text(jobHistory?.Error ?? "Saved cancellation history is unavailable.",13,"MutedBrush"),
            Ui.Button("Reload saved history",ReloadJobHistory)));
        if(Section=="Devices"){BuildAndroid();var list=new ListBox{MaxHeight=160};Ui.Rows(list,snapshot.Array("devices"),"address","state");
            page.Children.Add(Card("Observed network activity",Ui.Text("Recent socket observations · "+TimeOf(snapshot.Number("capturedAt")),13,"MutedBrush"),list));return;}
        if(Section=="Connection"){BuildConnection();return;}
        if(Section=="Appearance")
        {
            var panel=Ui.Column(Ui.Text("Appearance",21,bold:true));
            var theme=Ui.Select(panel,"Color theme",GatewayPalette.Names,preferences.Text("theme","Midnight") switch { "Dark" => "Midnight", "Light" => "Daylight", var value => value });
            var accent=Ui.Field(panel,"Custom accent (#RRGGBB, leave empty for theme)",preferences.Text("accent",""));
            var preview = new WrapPanel { Margin = new Thickness(0, 6, 0, 12) };
            panel.Children.Add(preview);
            void PreviewTheme()
            {
                preview.Children.Clear();
                var colors = GatewayPalette.Resolve(theme.SelectedItem?.ToString() ?? "Midnight", accent.Text.Trim(), false, App.SystemLight());
                foreach (string key in new[] { "CanvasBrush", "PanelBrush", "PrimaryBrush", "SecondaryBrush" })
                {
                    var brush = (System.Windows.Media.Brush)new System.Windows.Media.BrushConverter().ConvertFromString(colors[key])!;
                    preview.Children.Add(new Border { Width = 48, Height = 26, CornerRadius = new CornerRadius(7),
                        Margin = new Thickness(0, 0, 6, 0), Background = brush, ToolTip = key.Replace("Brush", "") });
                }
            }
            PreviewTheme();
            theme.SelectionChanged += (_, _) => PreviewTheme();
            accent.TextChanged += (_, _) => PreviewTheme();
            var translucent=Ui.Toggle(panel,"Subtle panel transparency",preferences.Flag("translucent"));
            var comfortable=Ui.Toggle(panel,"Comfortable job rows",preferences.Flag("comfortable"));
            var reduced=Ui.Toggle(panel,"Reduce motion",preferences.Flag("reduceMotion"));
            var enter=Ui.Toggle(panel,"Send with Enter (Shift+Enter inserts a new line)",preferences.Flag("enterSend"));
            var apply=Ui.Button("Apply appearance",()=>{
                if(accent.Text.Trim().Length>0 && !GatewayPalette.ValidAccent(accent.Text.Trim()))
                    throw new InvalidOperationException("Enter a six-digit hex color such as #91B9FF.");
                preferences["accent"]=accent.Text.Trim();preferences["translucent"]=translucent.IsChecked==true;
                preferences["theme"]=theme.SelectedItem!.ToString();preferences["comfortable"]=comfortable.IsChecked==true;
                preferences["reduceMotion"]=reduced.IsChecked==true;preferences["enterSend"]=enter.IsChecked==true;SavePreferences();
                var app=(App)Application.Current;
                app.Appearance=theme.SelectedItem.ToString()!;app.CustomAccent=accent.Text.Trim();
                app.Translucent=translucent.IsChecked==true;app.ApplyContrast();
                Navigate("Settings/Appearance");status.Text="Appearance saved.";
            },true);apply.IsEnabled=JobHistoryReady;panel.Children.Add(apply);page.Children.Add(Ui.Card(panel));return;
        }
        if(Section=="General")
        {
            var panel=new StackPanel();
            panel.Children.Add(Ui.Text("Keep Gateway available while you use your phone.",15,"MutedBrush"));
            var tray=Ui.Toggle(panel,"Run in the background when I close the window",
                !preferences.ContainsKey("tray") || preferences.Flag("tray"));
            tray.IsEnabled=JobHistoryReady;
            tray.Click+=(_,_)=>{preferences["tray"]=tray.IsChecked==true;SavePreferences();};
            panel.Children.Add(Ui.Text("Accepted jobs continue on the Gateway. Open Gateway from the notification area to return.",13,"MutedBrush"));
            page.Children.Add(Card("Background operation",panel));
        }
        if(Section=="General")
        {
            page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Appearance",20,bold:true),
                Ui.Text("Choose a theme and adjust accessibility preferences.",15,"MutedBrush"),
                Ui.Button("Customize appearance",()=>Navigate("Settings/Appearance")))));
            page.Children.Add(Ui.Card(Ui.Column(Ui.Text("Gateway preferences",20,bold:true),
                Ui.Text("Manage startup, updates and advanced controls.",15,"MutedBrush"),
                Ui.Actions(Ui.Button("Startup and updates",()=>Navigate("Settings/Updates")),
                    Ui.Button("Advanced options",()=>Navigate("Settings/Advanced"))))));
            BuildSimplePreferences();
            return;
        }
        if(Section=="Advanced")
        {
            var links=Ui.Column(Ui.Text("Advanced options",22,bold:true),
                Ui.Text("Configure technical controls for this installation.",15,"MutedBrush"));
            links.Children.Add(Ui.Actions(
                Ui.Button("Networking and remote access",()=>Navigate("Settings/Connection")),
                Ui.Button("Local and cloud AI",()=>Navigate("Settings/Models")),
                Ui.Button("Execution and intelligence",()=>Navigate("Settings/Execution")),
                Ui.Button("Devices and security",()=>Navigate("Settings/Devices")),
                Ui.Button("Updates",()=>Navigate("Settings/Updates")),
                Ui.Button("Appearance",()=>Navigate("Settings/Appearance")),
                Ui.Button("Tools and GitHub",()=>Navigate("Tools")),
                Ui.Button("Diagnostics and benchmarks",()=>Navigate("Diagnostics"))));
            page.Children.Add(Ui.Card(links));
        }
        if(Section!="General")page.Children.Add(Ui.Button("Back to settings",()=>Navigate("Settings/General")));
        BuildSettings();
        if(Section=="Advanced")page.Children.Add(Ui.Actions(Ui.Button("Full debug export",()=>OpenReports()),
            Ui.Button("Device access",()=>Navigate("Settings/Devices"))));
    }
    private void BuildSimplePreferences()
    {
        var panel = Ui.Column(Ui.Text("Startup and updates", 20, bold: true));
        page.Children.Add(Ui.Card(panel));
        Run(async () =>
        {
            var current = await Call("control-settings-read", new JsonObject { ["owner_principal"] = "local:single-user" });
            var desired = current.Object("desired");
            var writable = current.Array("writable_fields").Select(v => v?.ToString()).ToHashSet();
            if (!writable.Contains("start_at_login") && !writable.Contains("update_mode")) return;
            CheckBox? startup = null;
            ComboBox? updates = null;
            if (writable.Contains("start_at_login"))
            {
                startup = Ui.Toggle(panel, "Start Gateway when I sign in to Windows", desired.Flag("start_at_login"));
                panel.Children.Add(Ui.Text("Make Gateway available automatically after sign-in.", 13, "MutedBrush"));
            }
            if (writable.Contains("update_mode"))
            {
                string[] modes = ["notify", "auto", "off"];
                updates = Ui.Select(panel, "Update checks · notify, auto, or off", modes, desired.Text("update_mode", "notify"));
            }
            panel.Children.Add(Ui.Button("Save preferences", () => Run(async () =>
            {
                var changes = new JsonObject();
                if (startup is not null && startup.IsChecked != desired.Flag("start_at_login"))
                    changes["start_at_login"] = startup.IsChecked == true;
                if (updates is not null && updates.SelectedItem?.ToString() is string mode && mode != desired.Text("update_mode"))
                    changes["update_mode"] = mode;
                if (changes.Count == 0) { status.Text = "No preferences changed."; return; }
                var receipt = await Call("control-settings-patch", new JsonObject
                {
                    ["owner_principal"] = current.Text("principal_id"), ["installation_id"] = current.Text("installation_id"),
                    ["expected_revision"] = current["revision"]?.DeepClone(), ["command_id"] = "desktop-" + Guid.NewGuid().ToString("N"),
                    ["changes"] = changes
                });
                status.Text = "Preferences · " + receipt.Text("status").Replace('_', ' ');
                Navigate("Settings/General");
            }), true));
        });
    }

    private void BuildConnection()
    {
        var body=new StackPanel();
        body.Children.Add(Ui.Actions(Ui.Button("Connect phone",()=>Navigate("Connect phone"),true),Ui.Button("Test reachability",()=>Run(async()=>{
            await EnsureConnected(true);status.Text="Confirmed Gateway "+identity.Text("gateway_id")+" · "+identity.Text("principal_id");
        }))));
        var addresses=new StackPanel();
        body.Children.Add(Ui.Button("Show connection addresses",()=>Run(async()=>{
            var observed=await Call("workspace-connection-addresses");
            addresses.Children.Clear();
            var rows=observed.Array("addresses").OfType<JsonObject>().ToList();
            if(rows.Count==0) addresses.Children.Add(Ui.Text("No private address is available for the saved listener. Check the listen interface and restart Gateway when idle.",13,"MutedBrush"));
            foreach(var row in rows){
                string host=row.Text("address");
                string port=row.Text("port");
                addresses.Children.Add(Ui.Actions(
                    Ui.Text(row.Text("network")+" · "+host+":"+port+(row["local_tcp"]?.GetValue<bool>()==true?" · local TCP open":" · local TCP unavailable"),13,"MutedBrush"),
                    Ui.Button("Copy IP",()=>{Clipboard.SetText(host);status.Text="Gateway IP copied.";})));
            }
            if(rows.Count>0) addresses.Children.Add(Ui.Text("Local TCP checks do not verify access from the phone.",13,"MutedBrush"));
        })));
        body.Children.Add(addresses);
        var hostObservation=Ui.Text("Inspect this PC to observe the saved port, routes, VPN adapter signals, startup and firewall rule. No settings are changed.",13,"MutedBrush");
        body.Children.Add(Ui.Button("Inspect this PC",()=>Run(async()=>{
            var observed=await Call("workspace-connection-diagnostics");hostObservation.Text=observed.Text("summary");
        })));
        body.Children.Add(hostObservation);
        page.Children.Add(Card("Listener and network",body));Run(async()=>{
            var result=await Call("workspace-connection-read");var original=result.Object("settings");
            var host=Ui.Field(body,"Listen interface IP",original.Text("bind_host"));var port=Ui.Field(body,"Gateway port",original.Text("port"));
            var names=Ui.Field(body,"Allowed hostnames",original.Text("network_hostnames",""));var grace=Ui.Field(body,"Shutdown grace (seconds)",original.Text("shutdown_seconds"));
            body.Children.Add(Ui.Button("Apply connection settings",()=>Run(async()=>{
                if(!int.TryParse(port.Text,out int p)||!int.TryParse(grace.Text,out int g))throw new InvalidOperationException("Enter whole numbers for the port and shutdown grace.");
                var saved=await Call("workspace-connection-save",new JsonObject{["original"]=original.DeepClone(),["changes"]=new JsonObject{
                    ["bind_host"]=host.Text.Trim(),["port"]=p,["network_hostnames"]=names.Text.Trim(),["shutdown_seconds"]=g}});
                original=saved.Object("settings");status.Text="Saved. Restart when current work finishes to activate the listener.";
            }),true));
            body.Children.Add(Ui.Actions(Ui.Button("Restart when idle",()=>Run(async()=>{await Call("runtime-control",new JsonObject{["action"]="restart"});await RefreshSnapshot();})),
                Ui.Button("Allow scoped firewall rule",()=>Run(()=>Firewall(false))),Ui.Button("Remove firewall rule",()=>Run(()=>Firewall(true)))));
            async Task Firewall(bool remove){if(Confirm(remove?"Remove this Gateway’s private firewall rule?":"Allow Gateway traffic on the selected private or overlay interface? Overlay rules permit the overlay address range on all Windows profiles.")){
                await Call("workspace-connection-firewall",new JsonObject{["remove"]=remove});status.Text=remove?"Firewall rule removed.":"Scoped firewall rule applied.";} }
        });
    }
}
