using System.Text.Json.Nodes;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private sealed record ScheduleEntry(JsonObject Data)
    {
        public string Enabled => Data.Text("enabled")=="1" ? "On" : "Off";
        public string Title => Data.Text("title");
        public string Kind => Data.Text("kind");
        public string Next => Enabled=="Off" ? "Disabled" : LocalTime(Data.Number("due"));
        public string Recurrence => Data.Text("recurrence")=="DAILY" ? $"{Data.Text("local_time")} · {Data.Text("timezone")}" :
            Data.Number("period") is >0 and double seconds ? $"{seconds/3600:g} h" : "Once";
        public string State => Data.Text("state");
        public string Last => Data.Text("result");
        public string Unread => Data.Text("unread");
    }
    private static string LocalTime(double? stamp) => stamp is >0 ? DateTimeOffset.FromUnixTimeSeconds((long)stamp.Value).ToLocalTime().ToString("g") : "—";
    private void BuildSchedules()
    {
        var panel=new DockPanel(); var actions=new WrapPanel(); DockPanel.SetDock(actions,Dock.Top);panel.Children.Add(actions);
        var note=Ui.Text("Next runs are shown in "+TimeZoneInfo.Local.DisplayName,13,"MutedBrush");DockPanel.SetDock(note,Dock.Bottom);panel.Children.Add(note);
        var table=Table("Scheduled Gateway tasks");table.SelectionMode=DataGridSelectionMode.Single;
        foreach(var (title,property,width) in new[]{("Enabled","Enabled",65),("Task","Title",-2),("Kind","Kind",-2),("Next run","Next",125),("Repeats","Recurrence",160),("State","State",76),("Last result","Last",-2),("Alerts","Unread",55)})
            Column(table,title,property,width);
        panel.Children.Add(table); FillWindow(panel);
        ScheduleEntry? Selected()=>table.SelectedItem as ScheduleEntry;
        async Task Load()
        {
            var id=Selected()?.Data.Text("id");var result=await Call("schedule-list");
            var items=result.Array("items").OfType<JsonObject>().Select(j=>new ScheduleEntry(j)).ToList();
            table.ItemsSource=items;table.SelectedItem=items.FirstOrDefault(i=>i.Data.Text("id")==id);
            note.Text=$"{items.Count} schedules · {TimeZoneInfo.Local.DisplayName} · observed {DateTime.Now:T}";
        }
        async Task Edit(bool create)
        {
            var item=Selected(); if(!create&&item is null)return;
            var form=new StackPanel();
            var title=Ui.Field(form,"Task name",create?"":item!.Title);
            var kinds=new[]{"Reminder","Check saved job storage","Watch Crossref publications","Test approved repository mirror"};
            var kind=Ui.Select(form,"Task kind",kinds,create?kinds[0]:item!.Kind);kind.IsEnabled=create;
            var recurrence=Ui.Select(form,"Recurrence",new[]{"INTERVAL","DAILY"},create?"INTERVAL":item!.Data.Text("recurrence"));
            var hours=Ui.Field(form,"Repeat interval in hours (0 runs once)",create?"0":((item!.Data.Number("period")??0)/3600).ToString("0"));
            var zone=Ui.Field(form,"Timezone (IANA name, for example America/Toronto)",create?"UTC":item!.Data.Text("timezone"));
            var local=Ui.Field(form,"Daily local time (HH:MM)",create?"09:00":item!.Data.Text("local_time"));
            var days=Ui.Field(form,"Weekdays (0 Monday to 6 Sunday, separated by commas)",create?"0,1,2,3,4,5,6":item!.Data.Text("weekdays").Trim('[',']'));
            var missed=Ui.Select(form,"When an occurrence is more than five minutes late",new[]{"COALESCE","SKIP"},create?"COALESCE":item!.Data.Text("missed_run_policy"));
            form.Children.Add(Ui.Text("COALESCE runs once after downtime; SKIP waits for the next occurrence. Occurrences never overlap. Missing daylight-saving times are skipped; repeated times run once.",13,"MutedBrush"));
            void PolicyFields(){var daily=recurrence.SelectedItem?.ToString()=="DAILY";hours.IsEnabled=!daily;zone.IsEnabled=daily;local.IsEnabled=daily;days.IsEnabled=daily;}
            recurrence.SelectionChanged+=(_,_)=>PolicyFields();PolicyFields();
            TextBox? delay=null, query=null;
            if(create){delay=Ui.Field(form,"First run in minutes","60");query=Ui.Field(form,"Public search topic or approved repository");}
            if(!EditDialog(create?"Schedule task":"Edit schedule",form,"Save schedule"))return;
            if(!int.TryParse(hours.Text,out int repeat))throw new InvalidOperationException("Enter a repeat interval in hours.");
            if(!days.Text.Split(',').All(day=>int.TryParse(day.Trim(),out int value)&&value>=0&&value<=6))
                throw new InvalidOperationException("Enter weekdays 0 through 6, separated by commas.");
            var weekdays=new JsonArray(days.Text.Split(',').Select(day=>(JsonNode?)JsonValue.Create(int.Parse(day.Trim()))).ToArray());
            var args=new JsonObject{["title"]=title.Text,["hours"]=repeat,["recurrence"]=recurrence.SelectedItem?.ToString(),
                ["timezone"]=zone.Text,["local_time"]=local.Text,["weekdays"]=weekdays,["missed_run_policy"]=missed.SelectedItem?.ToString()};
            if(create){if(!int.TryParse(delay!.Text,out int min))throw new InvalidOperationException("Enter the delay in minutes.");
                args["delay"]=min;args["kind"]=kind.SelectedItem?.ToString();args["query"]=query!.Text;}
            else{args["id"]=item!.Data.Text("id");args["revision"]=item.Data["revision"]?.DeepClone();}
            await Call(create?"schedule-add":"schedule-change",args);await Load();
        }
        var toggle=Ui.Button("Enable / disable",()=>Run(async()=>{
            if(Selected() is not {} item)return;
            await Call("schedule-change",new JsonObject{["id"]=item.Data.Text("id"),["revision"]=item.Data["revision"]?.DeepClone(),["enabled"]=item.Enabled!="On"});await Load();
        }));
        var edit=Ui.Button("Edit",()=>Run(()=>Edit(false)));
        var cancel=Ui.Button("Cancel scheduled work",()=>Run(async()=>{
            if(Selected() is {} item && Confirm("Cancel the current occurrence and disable this schedule? Saved results remain available.")){
                await Call("schedule-cancel",new JsonObject{["id"]=item.Data.Text("id"),["revision"]=item.Data["revision"]?.DeepClone()});await Load();}
        }));
        var results=Ui.Button("Results and alerts",()=>Run(async()=>{
            if(Selected() is not {} item)return;
            var id=item.Data.Text("id");var result=await Call("schedule-results",new JsonObject{["id"]=id});
            ShowDetails(item.Title,result);
            if(result.Array("alerts").FirstOrDefault() is JsonNode alert && Confirm("Mark the displayed alerts as read?"))
                await Call("schedule-ack",new JsonObject{["id"]=id,["through"]=alert["due"]?.DeepClone()});
            await Load();
        }));
        var remove=Ui.Button("Remove",()=>Run(async()=>{
            if(Selected() is {} item && Confirm("Remove this schedule and its saved alerts?")){
                await Call("schedule-remove",new JsonObject{["id"]=item.Data.Text("id")});await Load();}
        }));
        actions.Children.Add(Ui.Button("Schedule task",()=>Run(()=>Edit(true)),true));actions.Children.Add(Ui.Button("Refresh",()=>Run(Load)));
        foreach(var b in new[]{toggle,edit,cancel,results,remove}){b.IsEnabled=false;actions.Children.Add(b);}
        table.SelectionChanged+=(_,_)=>{foreach(var b in new[]{toggle,edit,cancel,results,remove})b.IsEnabled=Selected()!=null;
            toggle.Content=Selected()?.Enabled=="On"?"Disable schedule":"Enable schedule";};
        Run(Load);
    }
    private bool EditDialog(string title,StackPanel body,string commit)
    {
        var dialog=new Window{Owner=this,Title=title,Width=Math.Min(640,SystemParameters.WorkArea.Width),MaxHeight=SystemParameters.WorkArea.Height*.85,
            SizeToContent=SizeToContent.Height,WindowStartupLocation=WindowStartupLocation.CenterOwner,Background=Ui.Brush("CanvasBrush")};
        body.Margin=new Thickness(18);
        body.Children.Add(Ui.Actions(Ui.Button(commit,()=>dialog.DialogResult=true,true),Ui.Button("Close",()=>dialog.DialogResult=false)));
        dialog.Content=new ScrollViewer{Content=body,VerticalScrollBarVisibility=ScrollBarVisibility.Auto};
        return dialog.ShowDialog()==true;
    }
}
