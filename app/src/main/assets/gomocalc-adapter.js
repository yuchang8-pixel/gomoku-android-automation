(() => {
    if (window.gomokuAssistant) return;

    const size = 15;
    let currentRequest = null;
    let activeRequest = null;

    function getStore() {
        return document.getElementById("app")?.__vue__?.$store;
    }

    function status() {
        const store = getStore();
        const ai = store?.state.ai;
        if (ai?.ready) {
            const path = ai.messages.find(message => message.startsWith("Engine: "))
                ?.slice("Engine: ".length);
            const mode = ai.fullEngine ? "完整引擎" : "兼容引擎";
            return { ready: true, build: "gomocalc.com · " + (path ?? mode) };
        }
        const message = ai?.outputs.error ??
            (ai ? `官网引擎加载 ${Math.floor(ai.loadingProgress * 100)}%` : "官网棋盘尚未挂载");
        return { ready: false, message };
    }

    function start(store, request) {
        activeRequest = request;
        const options = {
            rule: 0,
            thinkTimeOption: 0,
            turnTime: request.turnTime,
            matchTime: 9999000,
            maxDepth: 64,
            maxNodes: 0,
            threads: Math.min(request.threads, store.state.maxThreads),
            hashSize: request.hashSize,
            strength: 100,
            nbest: 1,
            candRange: 3,
            pondering: false,
            aiThinkBlack: false,
            aiThinkWhite: false,
        };

        try {
            for (const [key, value] of Object.entries(options)) {
                store.commit("settings/setValueNoSave", { key, value });
            }
            store.commit("position/new", size);
            for (const move of request.moves) store.commit("position/move", move);
            const expectedPlayer = request.playerStone === 1 ? "BLACK" : "WHITE";
            if (store.getters["position/playerToMove"] !== expectedPlayer) {
                throw new Error("官网棋盘的行棋方与识别棋色不一致");
            }

            store.commit("ai/clearUsedTime");
            store.commit("ai/setOutput", { key: "error", value: null });
            store.dispatch("ai/think").then(move => {
                if (Array.isArray(move) && move.length === 2 && move.every(Number.isInteger)) {
                    request.result = { move };
                } else {
                    request.result = { error: "官网引擎未返回有效坐标" };
                }
            }).catch(error => {
                request.result = { error: String(error) };
            });
        } catch (error) {
            request.result = { error: String(error) };
        }
    }

    window.gomokuAssistant = {
        status,
        submit(input) {
            currentRequest = { ...input, result: null };
        },
        poll(id) {
            const request = currentRequest;
            if (request?.id !== id) return { error: "官网搜索请求已取消" };
            const store = getStore();
            const ai = store?.state.ai;
            if (!ai) return { error: "无法访问官网棋盘或引擎" };
            if (activeRequest !== request && ai.ready && !ai.thinking) start(store, request);
            if (activeRequest === request && ai.outputs.error) {
                const error = ai.outputs.error;
                this.cancel(id);
                return { error };
            }
            return request.result ?? {};
        },
        cancel(id) {
            if (currentRequest?.id === id) currentRequest = null;
            const store = getStore();
            // The site's single-thread stop restarts Rapfi with its fallback weights.
            // Discard that search's result and let the same worker finish before reusing it.
            if (activeRequest?.id === id && !activeRequest.result && store?.state.supportThreads) {
                store.dispatch("ai/stop");
            }
        },
    };
})();
