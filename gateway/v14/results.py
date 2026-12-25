"""One cap after complete result assembly, with explicit structured incompleteness."""
import hashlib
import json
import re

_CONTINUATION_KEYS = frozenset({
    'nextCursor', 'next_cursor', 'cursor', 'endCursor', 'view_cursor', 'continuation', 'search_id',
    'index_cursor', 'next_index_cursor', 'next_page', 'nextPage', 'next_page_token', 'nextPageToken',
    'next_line', 'nextLine', 'next_offset', 'nextOffset', 'next_result_offset',
})
_ASSEMBLED_CONTINUATION = re.compile(
    r'"(' + '|'.join(sorted(_CONTINUATION_KEYS)) + r')"\s*:\s*("(?:[^"\\]|\\.)*"|[0-9]{1,18}(?![.0-9eE]))')


class ToolViewCapacity(ValueError):
    pass

def bound_result(value,maximum):
    text=value if isinstance(value,str) else json.dumps(value,ensure_ascii=False,separators=(',',':'))
    if maximum<=0 or len(text)<=maximum: return text
    continuations=[];identities=[]
    def retain(node):
        pending=[(node,0)];visited=0
        while pending:
            current,depth=pending.pop();visited+=1
            if depth>64 or visited>100000: raise ToolViewCapacity('TOOL_VIEW_CAPACITY: result structure exceeds receipt traversal bound')
            if isinstance(current,dict):
                for key,item in current.items():
                    if key in _CONTINUATION_KEYS and isinstance(item,(str,int)) and not isinstance(item,bool) and item != '':
                        if len(str(item))>4096: raise ToolViewCapacity('TOOL_VIEW_CAPACITY: continuation exceeds safe receipt limit')
                        continuations.append({'key':key,'value':item})
                    if (key in {'continuation_call', 'correction_call', 'continuation', 'nextCursor', 'next_cursor'} or key.endswith('_continuation')) and isinstance(item,dict):
                        encoded=json.dumps(item,ensure_ascii=False,separators=(',',':'))
                        if len(encoded)>16384: raise ToolViewCapacity('TOOL_VIEW_CAPACITY: structured continuation exceeds receipt bound')
                        continuations.append({'key':key,'value':item})
                    if key.lower() in {'sha','head_sha','base_sha','blob_sha','tree_sha','commit_sha'} and isinstance(item,str): identities.append({'key':key,'value':item})
                    pending.append((item,depth+1))
            elif isinstance(current,list):
                pending.extend((item,depth+1) for item in current)
    try: retain(json.loads(text))
    except RecursionError as error:
        raise ToolViewCapacity("TOOL_VIEW_CAPACITY: result nesting exceeds safe parser bound") from error
    except json.JSONDecodeError:
        for match in _ASSEMBLED_CONTINUATION.finditer(text):
            try:
                position = json.loads(match.group(2))
            except json.JSONDecodeError:
                continue
            retain({match.group(1):position})
        identities.extend({'key':'sha','value':match.group()} for match in re.finditer(r'\b[0-9a-fA-F]{40}(?:[0-9a-fA-F]{24})?\b',text))
    envelope={'schema':'gateway.bounded-result.v1','complete':False,'truncated':True,
              'source_sha256':hashlib.sha256(text.encode()).hexdigest(),'source_characters':len(text),
              'continuations':list({(x['key'],json.dumps(x['value'],sort_keys=True)):x for x in continuations}.values()),
              'identities':list({(x['key'],x['value']):x for x in identities}.values()),
              'coverage':'partial model view; full result retained in the turn checkpoint','excerpt':''}
    def render():return json.dumps(envelope,ensure_ascii=False,separators=(',',':'))
    if len(render())>maximum: raise ToolViewCapacity('TOOL_VIEW_CAPACITY: exact continuation receipt cannot fit')
    lo,hi=0,len(text)
    while lo<hi:
        mid=(lo+hi+1)//2;envelope['excerpt']=text[:mid]
        if len(render())<=maximum:lo=mid
        else:hi=mid-1
    envelope['excerpt']=text[:lo]
    return render()
