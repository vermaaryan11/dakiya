# Phase 0: Check the computer, create project memory

## What we built, in five simple sentences
1. We checked that Java, Docker, Docker Compose, Git and Python work on this laptop.
2. We started a Git repository on the branch `main`.
3. We told Git which files it must never save, such as `.env` (passwords) and `target/` (build output).
4. We wrote `CLAUDE.md`, a short memory file that any new Claude Code chat reads first.
5. We created the `docs/` folder, which will record progress, decisions and results.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Webhook | An automatic HTTP message one app sends another when something happens | the whole project |
| At-least-once | A message may arrive twice, but never zero times | CLAUDE.md, rule list |
| Repository | A folder whose history Git remembers | `.git/` |
| .gitignore | A list of files Git must never save | `.gitignore` |
| Line endings | Windows ends lines with CR+LF, Linux with LF; shell scripts break with CR+LF | `.gitattributes` |

## Follow one request
No requests yet. In Phase 1 we start the first server.

## The most important code
```
.env          <- in .gitignore, so passwords never reach GitHub
mvnw text eol=lf   <- in .gitattributes, so the Maven script runs inside Linux containers
```

## What can go wrong
| Problem | What Dakiya does |
|---------|------------------|
| `.env` pushed to GitHub | Prevented by `.gitignore`; if it ever happens, change every password at once |
| Script has Windows line endings | `.gitattributes` forces LF for `mvnw` and `*.sh` |

## Try it yourself
1. Run `git check-ignore -v .env`. Git tells you which rule ignores it.
2. Run `git status` and notice that `.env` never appears.
3. Open `CLAUDE.md` and read rules R1 to R11.

## Interview questions
1. What problem does Dakiya solve? — PayApp must tell FoodApp "order 101 is paid". If FoodApp is down the message is lost; if it is slow PayApp waits. Dakiya saves the message, replies at once and keeps retrying.
2. What does at-least-once mean? — Every accepted message arrives one or more times. Repeats carry the same ID so the receiver can ignore them.
3. Why is at-least-once easier than exactly-once? — The sender cannot know if a lost reply means "not received" or "received"; sending again is the only safe choice.
4. Why must `.env` never go to GitHub? — It holds real passwords and keys; bots scan GitHub for leaked secrets within minutes.
5. Why keep project memory in files? — Each new chat starts empty; files in Git survive and can be reviewed.
