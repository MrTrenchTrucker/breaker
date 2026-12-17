"""Job routes of the refusals fake: the dictation upload, its polls and the done log line.

A mixin for the fake request handler. A queued job answers queued for POLLS_BEFORE_DONE
polls and then done; the done body is shaped like the real one, its result is an object
whose "text" is the transcript. Break switches (read at construction, value "1"):
BREAK_JOB_FAILS answers failed; BREAK_JOB_STUCK never finishes; BREAK_POLL_429 answers a
429 on every poll; BREAK_LOG_PHRASE writes the transcript into the log at done. The
healthy log line at done carries no transcript.
"""
import json

from refusals_fake_core import (
    BAD_REQUEST_BODY, NOT_FOUND_BODY, RATE_LIMIT_429_BODY, WHISPER_401_BODY,
    parse_audio_part,
)


class JobRoutes(object):
    """Upload and poll routes; the handler supplies reply, resolve_or_none and the server."""

    def do_whisper_upload(self, body):
        entry = self.resolve_or_none()
        if entry is None:
            if self.server.breaks['BREAK_WHISPER_NO_TOKEN_200']:
                return self.reply(202, '{"job_id":"1","status":"queued"}')
            return self.reply(401, WHISPER_401_BODY)
        if self.server.breaks['BREAK_NO_TRANSCRIPTION']:
            # An authenticated upload to a stack with no transcription service: 404.
            return self.reply(404, NOT_FOUND_BODY)
        # The whisper front reads only the file part; a text part is ignored.
        if not parse_audio_part(body, self.headers.get('Content-Type')):
            return self.reply(400, BAD_REQUEST_BODY)
        job_id = self.server.state.enqueue_job()
        return self.reply(202, '{"job_id":"%d","status":"queued"}' % job_id)

    def do_job_poll(self, path):
        if self.resolve_or_none() is None:
            return self.reply(401, WHISPER_401_BODY)
        try:
            job_id = int(path.rsplit('/', 1)[-1])
        except ValueError:
            return self.reply(404, NOT_FOUND_BODY)
        if self.server.breaks['BREAK_POLL_429']:
            return self.reply(429, RATE_LIMIT_429_BODY, retry_after=1)
        job = self.server.state.poll_job(job_id)
        if job is None:
            return self.reply(404, NOT_FOUND_BODY)
        if self.server.breaks['BREAK_JOB_FAILS']:
            return self.reply(200, '{"status":"failed","result":null,'
                                   '"error":"the transcription service failed"}')
        if self.server.breaks['BREAK_JOB_STUCK'] or job['polls'] <= self.server.polls_before_done:
            return self.reply(200, '{"status":"queued","result":null}')
        if self.server.state.mark_done(job_id):
            self.log_done()
        transcript = {'text': self.server.transcript, 'segments': []}
        return self.reply(200, '{"status":"done","result":%s}' % json.dumps(transcript))

    def log_done(self):
        # One line when the job finishes. BREAK_LOG_PHRASE writes the transcript the owner
        # gets back into that line; the healthy line carries fixed text only.
        logs_file = self.server.logs_file
        if not logs_file:
            return
        with self.server.state.lock:
            with open(logs_file, 'a', encoding='ascii') as handle:
                if self.server.breaks['BREAK_LOG_PHRASE']:
                    handle.write('transcription job done text=%s\n' % self.server.transcript)
                else:
                    handle.write('transcription job done\n')
