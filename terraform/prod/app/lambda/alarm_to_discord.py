"""CloudWatch 경보(SNS)를 디스코드 웹훅으로 보낸다.

웹훅 주소는 비밀값이라 Terraform·Lambda 설정에 두지 않고, 부를 때마다 SSM 에서 읽는다(WEBHOOK_PARAMETER 이름).
보내는 것은 경보 이름·설명·상태·사유(지표 값)뿐이다. 회원·작업 번호나 로그 내용은 경보에 없다.
전송이 실패하면 예외로 끝내 SNS 가 다시 보내게 한다.
"""
import json
import os
import urllib.error
import urllib.request

DISCORD_CONTENT_MAX = 2000
TIMEOUT_SECONDS = 5
# 디스코드 앞단은 기본 Python User-Agent 를 막는다.
USER_AGENT = "checkout-alarm-to-discord (https://github.com/depromeet/checkout-server, 1.0)"


def handler(event, context):
    url = read_parameter(os.environ["WEBHOOK_PARAMETER"])
    for record in event["Records"]:
        post(url, build_payload(json.loads(record["Sns"]["Message"])))


def build_payload(alarm):
    state = alarm.get("NewStateValue", "?")
    mark = "🔴" if state == "ALARM" else "🟢" if state == "OK" else "⚪"
    lines = [
        f"{mark} [CloudWatch] {alarm.get('AlarmName', '?')}: {alarm.get('OldStateValue', '?')} → {state}",
        alarm.get("AlarmDescription") or "",
        alarm.get("NewStateReason") or "",
    ]
    content = "\n".join(line for line in lines if line)
    if len(content) > DISCORD_CONTENT_MAX:
        content = content[: DISCORD_CONTENT_MAX - 1] + "…"
    return {"content": content, "allowed_mentions": {"parse": []}}


def read_parameter(name):
    import boto3  # Lambda 실행 환경에 있다. 테스트는 이 함수를 바꿔 끼워 boto3 없이 돈다.

    return boto3.client("ssm").get_parameter(Name=name, WithDecryption=True)["Parameter"]["Value"]


def post(url, payload):
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "User-Agent": USER_AGENT},
        method="POST",
    )
    # 4xx·5xx 는 urlopen 이 HTTPError 로 던진다. 예외 메시지에 웹훅 주소가 들어가지 않게 상태만 남긴다.
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS) as response:
            print(f"디스코드 전송: status={response.status}")
    except urllib.error.HTTPError as e:
        raise RuntimeError(f"디스코드 전송 실패: status={e.code}") from None
