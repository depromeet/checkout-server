"""alarm_to_discord.py 검사. 실행: python3 -m unittest discover -s terraform/prod/app/lambda"""
import json
import unittest
from unittest import mock

import alarm_to_discord


def sns_event(alarm):
    return {"Records": [{"Sns": {"Message": json.dumps(alarm)}}]}


ALARM = {
    "AlarmName": "checkout-prod-jobs-oldest-age",
    "AlarmDescription": "워커가 멈췄을 수 있다",
    "NewStateValue": "ALARM",
    "OldStateValue": "OK",
    "NewStateReason": "Threshold Crossed: 1 datapoint [960.0] was greater than the threshold (900.0).",
    "StateChangeTime": "2026-12-09T12:00:00.000+0000",
}


class BuildPayloadTest(unittest.TestCase):
    def test_경보_이름_상태_사유를_담는다(self):
        payload = alarm_to_discord.build_payload(ALARM)

        self.assertIn("checkout-prod-jobs-oldest-age", payload["content"])
        self.assertIn("ALARM", payload["content"])
        self.assertIn("워커가 멈췄을 수 있다", payload["content"])
        self.assertIn("960.0", payload["content"])

    def test_멘션을_막는다(self):
        payload = alarm_to_discord.build_payload(ALARM)

        self.assertEqual({"parse": []}, payload["allowed_mentions"])

    def test_디스코드_글자_제한을_넘지_않는다(self):
        payload = alarm_to_discord.build_payload(dict(ALARM, NewStateReason="x" * 5000))

        self.assertLessEqual(len(payload["content"]), 2000)

    def test_회복은_OK로_보낸다(self):
        payload = alarm_to_discord.build_payload(dict(ALARM, NewStateValue="OK", OldStateValue="ALARM"))

        self.assertIn("OK", payload["content"])


class HandlerTest(unittest.TestCase):
    def test_SSM에서_읽은_웹훅으로_보낸다(self):
        with mock.patch.dict("os.environ", {"WEBHOOK_PARAMETER": "/p/DISCORD_WEBHOOK_URL"}), \
                mock.patch.object(alarm_to_discord, "read_parameter", return_value="https://discord.test/hook") as read, \
                mock.patch.object(alarm_to_discord, "post") as post:
            alarm_to_discord.handler(sns_event(ALARM), None)

        read.assert_called_once_with("/p/DISCORD_WEBHOOK_URL")
        url, payload = post.call_args.args
        self.assertEqual("https://discord.test/hook", url)
        self.assertIn("checkout-prod-jobs-oldest-age", payload["content"])

    def test_전송이_실패하면_예외로_끝낸다(self):
        # 예외로 끝나야 SNS 가 다시 보낸다.
        with mock.patch.dict("os.environ", {"WEBHOOK_PARAMETER": "/p"}), \
                mock.patch.object(alarm_to_discord, "read_parameter", return_value="https://discord.test/hook"), \
                mock.patch.object(alarm_to_discord, "post", side_effect=OSError("down")):
            with self.assertRaises(OSError):
                alarm_to_discord.handler(sns_event(ALARM), None)


class PostTest(unittest.TestCase):
    def test_User_Agent와_JSON으로_보낸다(self):
        with mock.patch("urllib.request.urlopen") as urlopen:
            urlopen.return_value.__enter__.return_value.status = 204
            alarm_to_discord.post("https://discord.test/hook", {"content": "a"})

        request = urlopen.call_args.args[0]
        self.assertEqual("https://discord.test/hook?wait=true", request.full_url)
        self.assertEqual("application/json", request.get_header("Content-type"))
        self.assertTrue(request.get_header("User-agent"))
        self.assertEqual({"content": "a"}, json.loads(request.data))
        self.assertTrue(urlopen.call_args.kwargs.get("timeout"))

    def test_웹훅_주소의_쿼리를_지키며_wait를_켠다(self):
        with mock.patch("urllib.request.urlopen") as urlopen:
            urlopen.return_value.__enter__.return_value.status = 200
            alarm_to_discord.post("https://discord.test/hook?thread_id=1&wait=false", {"content": "a"})

        self.assertEqual("https://discord.test/hook?thread_id=1&wait=true", urlopen.call_args.args[0].full_url)

    def test_거절되면_주소_없이_상태만_담은_예외를_던진다(self):
        import urllib.error
        error = urllib.error.HTTPError("https://discord.test/hook/secret", 404, "Not Found", {}, None)
        with mock.patch("urllib.request.urlopen", side_effect=error):
            with self.assertRaises(RuntimeError) as raised:
                alarm_to_discord.post("https://discord.test/hook/secret", {"content": "a"})

        self.assertIn("404", str(raised.exception))
        self.assertNotIn("secret", str(raised.exception))


if __name__ == "__main__":
    unittest.main()
