import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema;
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool;
import kotlinx.serialization.json.*;
class SchemaFields {
 public static void main(String[] args) {
  for (String n : new String[]{"github_context_inspect","github_pr_inspect","github_ci"}) {
   JsonObject schema=GitHubActionSchema.INSTANCE.compactRead(GitHubOperationTool.INSTANCE.definition(n,n)).getInputSchema();
   System.out.println(n);
   for (var p:schema.entrySet()) System.out.println(p.getKey()+"="+p.getValue().toString().length());
   for (var p:((JsonObject)schema.get("properties")).entrySet()) if(p.getValue().toString().length()>150) System.out.println("  "+p.getKey()+"="+p.getValue().toString().length());
  }
 }
}
