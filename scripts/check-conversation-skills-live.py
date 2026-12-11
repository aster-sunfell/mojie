#!/usr/bin/env python3
"""Run conversation/Skill acceptance against an already configured isolated API. Set MOJIE_SESSION_TOKEN to a test account session."""
import argparse
import io
import json
import os
from pathlib import Path
import time
import urllib.request
import uuid
import zipfile

p=argparse.ArgumentParser()
p.add_argument('--base-url', default='http://127.0.0.1:19080/api/v1')
p.add_argument('--output', type=Path, required=True)
a=p.parse_args()
headers={'X-Mojie-Request':'1','Cookie':'mojie_session='+os.environ['MOJIE_SESSION_TOKEN']}
report={'cases':[], 'scope':'Live technical acceptance; literary quality remains subject to author review.'}
def save(): a.output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
def api(path,method='GET',body=None):
    req=urllib.request.Request(a.base_url+path,method=method,data=None if body is None else json.dumps(body,ensure_ascii=False).encode(),headers={**headers,'Content-Type':'application/json'})
    with urllib.request.urlopen(req,timeout=30) as response:return json.load(response)['data']
def turn(conversation,content,task='ASSISTANT',chapter=None,mentions=None):
    c=api('/conversations/'+conversation)
    body={'content':content,'clientRequestId':str(uuid.uuid4()),'expectedConversationSeq':c['lastSeq'],'skillMentions':mentions or []}
    if chapter:body['content']=chapter['title']+'：'+content
    receipt=api('/conversations/'+conversation+'/messages','POST',body)
    entry={'input':body,'receipt':receipt};report['cases'].append(entry);save();print('START',receipt['replyJobId'],flush=True)
    end=time.monotonic()+330
    while time.monotonic()<end:
        job=api('/conversation-reply-jobs/'+receipt['replyJobId'])
        if job['status'] in ('SUCCEEDED','FAILED','CANCELLED'):break
        time.sleep(1)
    entry.update(job=job,resources=api('/conversation-reply-jobs/'+receipt['replyJobId']+'/resources'));save();print('FINISH',job['status'],job.get('failureMessage'),flush=True)
    return entry

try:
    report['model']=api('/system/capabilities')['modelId']
    project=api('/projects','POST',{'title':'连续对话与上下文 Skill 真实验收'})
    report['projectId']=project['id']
    chapter=api('/projects/'+project['id']+'/chapters','POST',{'title':'河边'})
    chapter=api('/chapters/'+chapter['id']+'/content','PUT',{'content':'林舟来到河边。他游到了对岸。','expectedVersion':chapter['version']})
    api('/projects/'+project['id']+'/settings','POST',{'type':'CHARACTER','title':'林舟','content':'林舟不会游泳，遇到深水只能走桥或乘船。他也怕火。'})
    buffer=io.BytesIO()
    with zipfile.ZipFile(buffer,'w') as z:
        z.writestr('SKILL.md','---\nname: saved-chapter-report\ndescription: 按作者要求分析章节与人物设定的一致性。\n---\n阅读 references/report.md、目标章节及人物设定，在对话中写出检查报告。\n')
        z.writestr('references/report.md','引用已保存的章节原文，结合设定说明人物行为是否一致。\n')
        z.writestr('assets/data.bin',bytes([0,255,1]))
    boundary='mojie-'+uuid.uuid4().hex
    raw=b'--'+boundary.encode()+b'\r\nContent-Disposition: form-data; name="files"; filename="report.zip"\r\nContent-Type: application/zip\r\n\r\n'+buffer.getvalue()+b'\r\n--'+boundary.encode()+b'--\r\n'
    req=urllib.request.Request(a.base_url+'/skills/import',data=raw,headers={**headers,'Content-Type':'multipart/form-data; boundary='+boundary})
    with urllib.request.urlopen(req,timeout=30) as response:upload=json.load(response)['data']
    assert upload['status']=='READY',upload
    skill=api('/skills/'+upload['skillId'])['skill'];api('/skills/'+skill['id'],'PATCH',{'expectedVersion':skill['version'],'enabled':True})
    report['skillId']=skill['id'];report['versionId']=upload['versionId']
    conversation=api('/projects/'+project['id']+'/conversations','POST')['id'];report['conversationId']=conversation
    turn(conversation,'请记住，林舟怕火。这轮只记住这一点，不用生成报告。')
    turn(conversation,'结合上一轮的特点，用一句话说明他见到火把会如何反应。这轮不用生成报告。')
    result=turn(conversation,'使用 saved-chapter-report 为已保存章节写一份检查报告。章节 ID 为 '+chapter['id']+'。读取指导、参考资料、章节与人物设定，在回复中给出报告。')
    edit=turn(conversation,'读取本轮完整目标章及人物设定，林舟不会游泳。只把“他游到了对岸。”改成“他沿桥走到了对岸。”，其余原样保留，提交完整候选稿。','CHAPTER_EDIT',chapter)
    if edit['job']['proposals']:
        proposal=api('/edit-proposals/'+edit['job']['proposals'][0]['proposalId'])
        edit['proposal']=proposal
        accepted=api('/edit-proposals/'+edit['job']['proposals'][0]['proposalId']+'/accept','POST',{'expectedVersion':chapter['version']})
        edit['acceptance']=accepted
        edit['savedChapter']=api('/chapters/'+chapter['id'])
    report['technicalAssertions']={'allSucceeded':all(e['job']['status']=='SUCCEEDED' for e in report['cases']),'thirdTurnLoadedSkill':'saved-chapter-report' in result['resources']['skills'],'editApplied':edit.get('savedChapter',{}).get('content')=='林舟来到河边。他沿桥走到了对岸。'}
    save()
except Exception as error:
    report['auditError']=str(error);save();raise
