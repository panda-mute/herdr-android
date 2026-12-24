package com.makefunstuff.herdr.core.chat

import com.makefunstuff.herdr.core.api.AgentSessionRef
import com.makefunstuff.herdr.core.ssh.HerdrCommands.quote
import com.makefunstuff.herdr.core.ssh.MachineConnection
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * A transcript read a page at a time from its end, then followed. A pinned set of rollout files: offsets are
 * in their concatenation (including missing final newlines). Lines come whole, each as `<offset> <line>`, and
 * without the pictures in them: an agent that looks at a screenshot writes a megabyte of base64 into one line,
 * which the chat never shows, and pages counted with it were nothing but that. The first 6,000 characters of
 * such a run stay: a call's output may be a long hex dump, of which the chat shows as much. Codex goes on in a
 * new file when you go back in a conversation (or resume it): the read ends then, for the next to take that one.
 */
internal object TranscriptPages {
    /** What one page carries, pictures not counted. */
    const val PAGE = 512_000

    /** How many pages one "Load earlier messages" reads at most while they say nothing new ([tells]). */
    private const val READS = 6
    private const val MAX_LINE = 4_000_000
    private const val MAX_KEPT = 32_000_000

    /** After the first page's lines; what follows is written as the agent works. */
    private const val LIVE = "@@live"
    private const val END = "@@end"

    /** The session goes on in another file: the shell around the reader stays, so its end alone wouldn't say so. */
    private const val MOVED = "@@moved"

    private val script = """
        import os,sys,json,base64,mmap,re,signal,subprocess,threading,time
        mode,amount=sys.argv[1],int(sys.argv[2]); out=sys.stdout.buffer
        blob=re.compile(rb'(?<![A-Za-z0-9+/])([A-Za-z0-9+/]{6000})[A-Za-z0-9+/]{2000,}={0,2}')
        def put(at,line): out.write(b'%d '%at+blob.sub(rb'\1',line.rstrip(b'\n'))+b'\n')
        if mode=='open':
            paths=sys.argv[4].splitlines() or [sys.argv[3]]
            files=[]; end=0
            for path in paths:
                with open(path,'rb') as f:
                    st=os.fstat(f.fileno()); n=st.st_size; sep=0
                    if n:
                        with mmap.mmap(f.fileno(),n,access=mmap.ACCESS_READ) as m:
                            if path!=paths[-1]: sep=int(m[n-1:n]!=b'\n')
                            else: n=m.rfind(b'\n')+1
                    files.append([path,st.st_dev,st.st_ino,n,sep]); end+=n+sep
            live=end-n
            print(base64.urlsafe_b64encode(json.dumps(files).encode()).decode())
        else:
            files=json.loads(base64.urlsafe_b64decode(sys.argv[3])); end=int(sys.argv[4])
        base=sum(f[3]+f[4] for f in files); start=end; page=[]; got=0
        for path,dev,ino,n,sep in reversed(files):
            base-=n+sep
            if base>=end or got>=amount: continue
            e=min(n,end-base)
            if e:
                with open(path,'rb') as f:
                    st=os.fstat(f.fileno())
                    if (dev,ino)!=(st.st_dev,st.st_ino) or st.st_size<n: sys.exit(2)
                    with mmap.mmap(f.fileno(),n,access=mmap.ACCESS_READ) as m:
                        while e and got<amount:
                            s=m.rfind(b'\n',0,e-1)+1
                            line=blob.sub(rb'\1',m[s:e]); page.append((base+s,line)); got+=len(line); e=s
            start=base+e
        print(start,flush=True)
        for at,line in reversed(page): put(at,line)
        out.write(b'$LIVE\n' if mode=='open' else b'$END\n'); out.flush()
        if mode=='open':
            path,n=files[-1][0],files[-1][3]
            tail=subprocess.Popen(['tail','-c','+'+str(n+1),'-F',path],stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
            def stop(*_): tail.kill(); os._exit(0)
            signal.signal(signal.SIGTERM,stop)
            name=re.match(r'rollout-.{19}-([0-9a-f-]{36})',os.path.basename(path))
            def moved():
                days=os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(path))))
                while True:
                    time.sleep(2)
                    for d in {os.path.dirname(path),os.path.join(days,time.strftime('%Y/%m/%d'))}:
                        try: names=os.listdir(d)
                        except OSError: continue
                        if any(name.group(1)+'_' in x and x>os.path.basename(path) for x in names):
                            out.write(b'$MOVED\n'); out.flush(); stop()
            if name and sys.argv[5:]==['codex']: threading.Thread(target=moved,daemon=True).start()
            try:
                for line in tail.stdout:
                    if not line.endswith(b'\n'): break
                    put(live+n,line); n+=len(line); out.flush()
            finally: tail.kill()
    """.trimIndent()

    fun openCommand(ref: AgentSessionRef, amount: Int): String =
        "kind=${quote(ref.kind)}; value=${quote(ref.value)}; agent=${quote(ref.agent)}; f=''; all=''\n" +
            TranscriptFollower.FIND + "\n[ -f \"\u0024f\" ] || { echo @@missing; exit; }; " +
            "command -v python3 >/dev/null || { echo @@unsupported; exit; }; " +
            "python3 -c ${quote(script)} open $amount \"\$f\" \"\$all\" ${quote(ref.agent)} & child=\$!; " +
            "trap 'kill \$child 2>/dev/null' EXIT HUP INT TERM; cat >/dev/null # herdr-page-open"

    /** The lines before [end], a line's start. */
    fun pageCommand(token: String, end: Long, amount: Int = PAGE): String =
        "python3 -c ${quote(script)} page $amount ${quote(token)} $end # herdr-page-read"

    /** Read only Codex's newest model record, without transferring older chat/tool output. */
    fun modelCommand(token: String): String {
        val scan = """
            import sys,json,base64,os
            files=json.loads(base64.urlsafe_b64decode(sys.argv[1]))
            for path,dev,ino,n,sep in reversed(files):
                with open(path,'rb') as f:
                    st=os.fstat(f.fileno())
                    if (dev,ino)!=(st.st_dev,st.st_ino) or st.st_size<n: sys.exit(2)
                    end=n; rest=b''
                    while end:
                        start=max(0,end-65536); f.seek(start)
                        parts=(f.read(end-start)+rest).split(b'\n')
                        rest=parts.pop(0) if start else b''
                        for line in reversed(parts):
                            if b'"turn_context"' not in line and b'"session_meta"' not in line: continue
                            try: obj=json.loads(line)
                            except (ValueError,UnicodeError): continue
                            if obj.get('type') not in ('turn_context','session_meta'): continue
                            p=obj.get('payload',{}); settings=(p.get('collaboration_mode') or {}).get('settings') or {}
                            model=p.get('model') or settings.get('model')
                            if model:
                                print(json.dumps({'type':'turn_context','payload':{'model':model,'effort':p.get('effort',p.get('reasoning_effort',settings.get('reasoning_effort')))}}))
                                sys.exit(0)
                        end=start
                        if len(rest)>4000000: rest=b''
        """.trimIndent()
        return "python3 -c ${quote(scan)} ${quote(token)} # herdr-model-metadata"
    }

    /** A transcript line and where it starts. */
    class Line(val at: Long, val text: String)

    /** Whole lines from [start] on. */
    class Page(val start: Long, val lines: List<Line>)

    /** The page [pageCommand] printed. */
    fun page(input: InputStream): Page {
        val r = input.bufferedReader()
        val start = r.readLine()?.toLongOrNull() ?: throw IOException("History file changed or was unavailable")
        val lines = ArrayList<Line>()
        while (true) {
            val l = r.readLine() ?: throw IOException("Short history page")
            if (l == END) return Page(start, lines)
            line(l)?.let(lines::add)
        }
    }

    private fun line(l: String): Line? {
        val space = l.indexOf(' ')
        val at = if (space > 0) l.substring(0, space).toLongOrNull() else null
        return at?.let { Line(it, l.substring(space + 1)) }
    }

    /**
     * What came before [w], for one "Load earlier messages": a page, and more while what was read says
     * nothing new to read ([tells]), so a tap always shows something until the start is reached.
     */
    suspend fun earlier(connection: MachineConnection, w: Window): Page = withContext(Dispatchers.IO) {
        earlier(w.start, w::fresh) { end -> connection.start(pageCommand(w.token, end)).use { page(it.input) } }
    }

    /** [earlier] with any way to read the page before an offset, for tests. */
    suspend fun earlier(from: Long, make: () -> Transcript, read: suspend (end: Long) -> Page): Page {
        var got = Page(from, emptyList())
        var reads = 0
        while (got.start > 0 && reads++ < READS && !tells(got.lines, make)) {
            val p = read(got.start)
            got = Page(p.start, p.lines + got.lines)
        }
        return got
    }

    /** Whether [lines] are worth a page: something you said, or a good few of the agent's own messages. */
    private fun tells(lines: List<Line>, make: () -> Transcript): Boolean {
        val items = make().also { t -> lines.forEach { t.feed(it.text, it.at) } }.items()
        return items.any { it is ChatItem.User } || items.count { it is ChatItem.Agent } >= 10
    }

    /** Returns false when the host has no Python/file; caller can use the portable follower. */
    suspend fun follow(connection: MachineConnection, ref: AgentSessionRef, amount: Int, make: () -> Transcript,
                       ready: (Window) -> Unit, update: (Window) -> Unit): Boolean = kotlinx.coroutines.coroutineScope {
        val proc = connection.start(openCommand(ref, amount))
        try {
            var supported = false
            val job = launch(Dispatchers.IO) {
                val r = proc.input.bufferedReader()
                val token = r.readLine()?.takeIf { it.isNotEmpty() && !it.startsWith("@@") } ?: return@launch
                val start = r.readLine()?.toLongOrNull() ?: return@launch
                supported = true
                val first = ArrayList<Line>()
                while (true) {
                    val l = r.readLine() ?: throw IOException("Short snapshot")
                    if (l == LIVE) break
                    line(l)?.let(first::add)
                }
                val w = Window(token, start, make)
                w.append(first)
                if (w.start > 0 && !tells(first, make)) {
                    val p = earlier(connection, w)
                    w.prepend(p)
                }
                ready(w)
                var unshown = false
                while (true) {
                    val l = line(r.readLine()?.takeIf { it != MOVED } ?: break) ?: continue
                    synchronized(w) {
                        val revision = w.transcript.revision
                        w.append(listOf(l))
                        // A burst is one update: more is there to read at once.
                        if (revision != w.transcript.revision) unshown = true
                        if (unshown && !r.ready()) { unshown = false; update(w) }
                    }
                }
            }
            job.join(); supported
        } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { proc.close() } }
    }

    /** The lines read so far, from [start] on, and the transcript they make. */
    class Window(val token: String, start: Long, private val make: () -> Transcript) {
        var start = start; private set
        private var lines = ArrayList<Line>()
        private var kept = 0
        var transcript = make(); private set
        var capped = false; private set

        fun fresh(): Transcript = make()

        /** [more] lines at the end. */
        fun append(more: List<Line>) {
            keep(more)
            more.forEach(::feed)
        }

        /** The page before the first line. */
        fun prepend(page: Page) {
            require(!capped && page.start <= start)
            val after = lines
            lines = ArrayList(page.lines.size + after.size)
            start = page.start
            kept = 0
            transcript = make()
            append(page.lines)
            append(after)
            if (start == 0L) lines = ArrayList()
        }

        private fun keep(more: List<Line>) {
            // At the start there is nothing left to put before them.
            if (start == 0L || capped) return
            lines.addAll(more)
            kept += more.sumOf { it.text.length }
            if (kept > MAX_KEPT) { capped = true; lines = ArrayList() }
        }

        private fun feed(line: Line) {
            if (line.text.length <= MAX_LINE) transcript.feed(line.text.removeSuffix("\r"), line.at)
        }
    }
}
