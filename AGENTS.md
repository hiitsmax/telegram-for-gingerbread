# AGENTS.md

## Required skills

- Use Ponytail: the simplest solution that works wins.

## Product Shape

`gingergram` is a native Android telegram client for Gingerbread 2.3.6 devices.

It must remain buildable with API 10 and without unnecessary runtime dependencies.
It must not become a modern app using AndroidX, Kotlin, or speculative architectures.

## Coding practices

- Quality minimum check: `ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew :app:assembleDebug`.
- When you are building something with the user, upon its request, that's the way to work:
    - Search like a senior developer about resources/forums back in the days
    - Search like a senior developer in Android API 10 Official best practices and docs
    - Create the minimal plan needed to accomplish the request with a quick-win/future-proofness method, showing the full plan in a coincise bullet point way to the user including code snippet to allow they evaluate your idea
        - When the user asks you to implement stick to the plan, do not expand, if you encounter bugs or problems along the way implement the quick wins and then tell the user in the final response
    - Wait to actually write code until the user ask you so
- In this repository we prefer less, elegant and well thought code instead of scope-creeping a request in long lines of code, abstractions
- Always use ponytail upon designing plan, writing code and review commit slices (in particoular the ponytail-audit and ponytail-gain)

## Language

Write all documentation and source-code comments in English.

## Runtime Debug

- We must be cognitive efficient, so for data flows you must implement, for debug releases, logs with an high level of details that shows the steps made, in which time, what the payload was and whatever is needed to understand the feature you are building or debugging, then read it from log cat
- When talking about something graphic insted remember that this is Android 2.3 and we do not have usual screen capture adb commands, you can autonomously extract screens, but I prefer you asking the user the elements you need precisely so that they can help you right on point making the screenshots
