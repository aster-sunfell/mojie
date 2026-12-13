"""Keep trace evidence and usage without copying raw model messages or provider credentials."""


def evidence(trace, ids):
    calls = trace["modelCalls"]
    seqs = {
        seq
        for call in calls
        if call["status"] == "SUCCEEDED"
        for seq in call["inputMessageSeqs"]
    }
    supplied = {
        msg["toolExecutionId"]
        for msg in trace["messages"]
        if msg["messageSeq"] in seqs and msg.get("toolExecutionId")
    }
    names = {value: key for key, value in ids.items()}
    sources = []
    for source in trace["sources"]:
        key = source.get("chapterId") or source.get("settingId")
        sources.append(
            {
                "kind": source["kind"],
                "resource": names.get(key),
                "provided": source["toolExecutionId"] in supplied,
            }
        )
    steps = [
        {
            "tool": step["toolName"],
            "status": step["status"],
            "provided": step["toolExecutionId"] in supplied,
            "skillId": (step.get("args") or {}).get("skillId"),
            "keyword": (step.get("args") or {}).get("keyword"),
        }
        for step in trace["steps"]
    ]
    result = {
        k: trace.get(k)
        for k in (
            "modelId",
            "promptHash",
            "toolSchemaHash",
            "errorCode",
            "modelCallCount",
            "toolCallCount",
            "toolTextCodepoints",
        )
    }
    result["modelConfig"] = {
        k: v
        for k, v in (trace.get("modelConfig") or {}).items()
        if k
        in ("apiPath", "maxOutputTokens", "contextWindowTokens", "contextWindowSource")
    }
    result["calls"] = [
        {
            k: call.get(k)
            for k in ("callIndex", "status", "finishReason", "errorCode", "usage")
        }
        for call in calls
    ]
    return dict(result, sources=sources, steps=steps)
