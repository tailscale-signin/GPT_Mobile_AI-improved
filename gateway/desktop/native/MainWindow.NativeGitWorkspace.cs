using System.Text.Json.Nodes;
using System.Windows.Controls;
using Gateway.Desktop.Core;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private StackPanel NativeGitWorkspace(JsonObject board, Func<string,string,Func<JsonObject?>,bool,Button> actionButton)
    {
        var panel=Ui.Column(Ui.Text("Local merge and rebase",17,bold:true),
            Ui.Text("Prepare a candidate from an exact branch revision. Review and tests follow in the existing workspace.",13,"MutedBrush"));
        JsonObject? Start(bool rebase)
        {
            var form=new StackPanel();
            var branch=Ui.Field(form,"Target branch");
            var target=Ui.Field(form,"Observed target commit");
            var upstream=rebase?Ui.Field(form,"Observed common ancestor commit"):null;
            if(!EditDialog(rebase?"Prepare local rebase":"Prepare local merge",form,"Prepare candidate"))return null;
            bool Exact(string value)=>System.Text.RegularExpressions.Regex.IsMatch(value,"^[a-f0-9]{40}$");
            string commit=target.Text.Trim().ToLowerInvariant();
            if(string.IsNullOrWhiteSpace(branch.Text)||!Exact(commit)||upstream is not null&&!Exact(upstream.Text.Trim().ToLowerInvariant()))
                throw new InvalidOperationException("Enter a target branch and exact observed commit identities.");
            var result=new JsonObject{["operation_id"]="git-"+Guid.NewGuid().ToString("N"),["target_branch"]=branch.Text.Trim(),["target_sha"]=commit};
            if(upstream is not null)result["upstream_sha"]=upstream.Text.Trim().ToLowerInvariant();
            return result;
        }
        panel.Children.Add(Ui.Actions(actionButton("Prepare merge","git_merge",()=>Start(false),true),
            actionButton("Prepare rebase","git_rebase",()=>Start(true),true)));
        foreach(var operation in board.Array("native_git_operations").OfType<JsonObject>())
        {
            string id=operation.Text("operation_id"), state=operation.Text("state");
            var observation=operation.Object("observation");
            string snapshot=observation.Text("snapshot_sha256");
            bool current=operation.Text("source_sha")==board.Text("head_sha");
            JsonObject Arguments(bool pinned=false)
            {
                var value=new JsonObject{["operation_id"]=id};
                if(pinned)value["snapshot_sha256"]=snapshot;
                return value;
            }
            var card=Ui.Column(Ui.Text(operation.Text("kind")+" · "+state.Replace('_',' ').ToLowerInvariant(),15,bold:true),
                Ui.Text(operation.Text("target_branch")+" · "+operation.Text("target_sha"),12,"MutedBrush"));
            card.Children.Add(Ui.Actions(actionButton("Check operation","git_status",()=>Arguments(),current),
                actionButton("Import candidate","git_import",()=>Arguments(),current&&state=="COMPLETED"),
                actionButton("Continue","git_continue",()=>Arguments(true),current&&state=="AWAITING_CONTINUE"&&snapshot.Length==64),
                actionButton("Abort","git_abort",()=>Arguments(true),current&&snapshot.Length==64&&new[]{"CONFLICTED","AWAITING_CONTINUE","UNKNOWN","PREPARED","PREPARATION_INCOMPLETE"}.Contains(state))));
            foreach(var conflict in observation.Array("conflicts").OfType<JsonObject>())
            {
                string path=conflict.Text("path");
                card.Children.Add(Ui.Text(path,14,bold:true));
                card.Children.Add(Ui.Actions(actionButton("Read conflict","git_conflict",()=>{
                    var form=new StackPanel();var line=Ui.Field(form,"Start line","1");
                    form.Children.Add(Ui.Text("Read up to 80 lines. The Commands tab retains the text and next line cursor.",12,"MutedBrush"));
                    if(!EditDialog("Read conflict source",form,"Read source"))return null;
                    if(!int.TryParse(line.Text,out int start)||start<1)throw new InvalidOperationException("Enter a positive start line.");
                    var value=Arguments();value["path"]=path;value["start_line"]=start;return value;
                },current&&state=="CONFLICTED"),actionButton("Resolve conflict","git_resolve",()=>{
                    var form=new StackPanel();form.Children.Add(Ui.Text(path,14,bold:true));
                    var content=Editor("Complete resolved file");form.Children.Add(content);
                    var remove=Ui.Toggle(form,"Delete this file",false);
                    if(!EditDialog("Resolve retained conflict",form,"Save resolution"))return null;
                    var value=Arguments(true);
                    value["resolutions"]=new JsonArray(new JsonObject{["path"]=path,["working_sha256"]=conflict["working_sha256"]?.DeepClone(),
                        ["content"]=remove.IsChecked==true?null:JsonValue.Create(content.Text)});
                    if(System.Text.Encoding.UTF8.GetByteCount(value.ToJsonString())>64000)throw new InvalidOperationException("The complete resolution exceeds the supported command size.");
                    return value;
                },current&&state=="CONFLICTED"&&snapshot.Length==64)));
            }
            card.Children.Add(Ui.Button("Native Git evidence",()=>ShowDetails("Retained native Git operation",operation)));
            panel.Children.Add(Ui.Card(card));
        }
        return panel;
    }
}
