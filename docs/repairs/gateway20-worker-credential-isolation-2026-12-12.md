# Ordinary worker release-credential isolation

## Confirmed defects and implementation

The compatibility language-server launcher inherited the complete Gateway process environment. It now uses the same explicit runtime-location allowlist and isolated home as the warm production language-server pool. A real child-process test exercises each path and confirms host secret variables are absent.

Host agent configuration previously allowed release signing references as provider credentials, or as environment values sent to local coding agents. Shared standalone control code now rejects known Android/Windows signing credential names, explicit signing-purpose names, and aliases equal to currently loaded signing values. The check runs at configuration admission, each credential resolution (including after rotation), workspace public-environment admission, and the physical child launch. Errors contain no secret or environment-variable name. Ordinary explicitly authorized provider credentials remain usable.

The physical launch validates before building the source catalog or starting a process. Host configuration imports the same standalone implementation carried by the sealed agent control program; generated repository code cannot replace that owner.

External MCP workers previously inherited signing secrets too. The modern supervisor now filters ambient signing-purpose values and aliases at the physical process boundary, rejects explicit signing grants, and preserves ordinary provider authentication. The legacy transport contains only the hook into this canonical owner. Real signed-MCP fixture execution verifies the resulting child environment.

## Executed verification

- Ten new tests passed, including four actual child-process checks, configuration/source/destination rejection, aliases after rotation, workspace-policy validation, and the direct control-launch boundary.
- 119 existing agent-adapter, workspace language-server, hierarchy, board and terminal cases passed.
- 74 combined credential-isolation, signed-manifest, MCP reliability and GitHub suspension cases passed after the MCP boundary change.
- Architecture ownership check passed; no canonical owner was duplicated.

## Scope

This closes concrete ordinary-worker environment leaks and unsafe signing-reference forwarding. It does not attest that arbitrary opaque credentials in an external key store are signing keys, or verify Windows ACLs, signing hardware, GitHub release-environment secret access, or independent processes outside Gateway. AC08 must retain those qualification limits; ordinary workers are never granted release authority by these changes.

Private repository-provider credential resolution applies the same rule. Two additional authenticated HTTP tests reject an explicit signing reference and a rotated alias before any provider request, while the preceding ordinary credential request still succeeds.
