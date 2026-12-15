package com.hypergryph.arknights.game.autochessBattle;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 卫戍协议（autochess 6101）战斗帧 306 / 348 / 354 / 332 / 366 / 364：
 * <b>严格解析器 + 可生成 builder + 自检</b>。
 *
 * <p>所有语法来自回放 {@code work/replay/act3autochess_battle_replay.bin}（2200 帧）的全量
 * 字节反推，判据有两条，缺一不可：
 * <ol>
 *   <li><b>正好消费完</b>：解析器逐字段前进，结束时 offset 必须等于 payload 长度；</li>
 *   <li><b>往返一致</b>：解析出的模型交给本类 builder 重建，必须与官方帧逐字节相同。</li>
 * </ol>
 * 回放全量结果（{@code work/tmp/ops/acp_ops.py check} 与 Java 侧 {@code FrameCheck} 一致）：
 * <pre>
 *   306  56/56 帧  312~749B   ACBattlePreparationStatusDn
 *   348 717/717 帧  10~104B   ACBattleStepDn
 *   354  32/32 帧  296~725B   ACScenePreparationStatusResp
 *   332   8/8  帧   11B       ACBattleSpPreparationPickDn
 *   366  93/93 帧   7/11/23B  ACBattleBroadcastDn
 *   364  37/37 帧   61~69B    ACBattleChatDn
 * </pre>
 *
 * <p>层格式（本类处理的都是 payload，不含 8 字节帧头）：整数一律大端，字符串 = u16 长度 + UTF-8，
 * 列表 = u16 条数 + 元素。
 *
 * <h2>306 = ACBattlePreparationStatusDn（正文 = ACBattlePreparationStatus）</h2>
 * <pre>
 * uidIndex u8 | hp i16 | round u8
 * | store: level u8, coin u8, upgradePrice u8, refreshPrice u8, isSpecialGoods u8,
 *          freeRefreshCnt i8, specialRefresh bool, goodsCnt u16,
 *          goodsCnt×{slotId u8, price u8, chessIdentifier i16, isFrozen bool}, refreshSeq u8
 * | charChess: u16 n, n×{instId u32, equipCnt u16, equipCnt×u32, chessIdentifier i16, bondMaxAdd i16, soldPrice u8}
 * | equipChess: u16 n, n×{instId u32, chessIdentifier i16}
 * | trapChess : 同 equipChess
 * | positions: u16 n, n×{instId u32, position u32, direction u8, chessType u8}
 * | bonds: u16 n, n×{isActive bool, stackPersistCnt i16, stackTmpCnt i16, bondIdentifier u8, charCnt u8}
 * | selfChoice: u16 optionsCnt, optionsCnt×{unitId str16, slotId u8, price u8}; 仅 optionsCnt>0 时再 str16 id
 * | maxDeploymentCnt u8
 * | effectEnemies: u16 n, n×{effectInstId u32, enemyId str16, count u8, fixedPosition u32, coin u8}
 * | roundAnalytics: u16 n, n×{chessIdentifier i16, count u8}, coinCost u8
 * | effectStatus: u16 n, n×{instId u32, instType u8, tag str16, valuesCnt u16, valuesCnt×u32}
 * | battleSpecialEffects: u16 n, n×{effectId str16, effectParam u32}
 * | playerSkillStatus: skillId str16, isActive bool, cost u8, usedCount u8, limitedCount u8,
 *                      availableRound u8, unlockCurValue u32, unlockTarValue u32
 * </pre>
 * 306 的前 13 个字段即 302 第 7 字段 preparationStatus 的玩家块；最后 3 个字段
 * （effectStatus / battleSpecialEffects / playerSkillStatus）此前只被当作「块尾 13B + 一个 band 串」，
 * 本次在 88 帧（306+354）上全部定死：{@code playerSkillStatus} 串后恰 13B；
 * {@code aceffect_band_*} 是 {@code playerSkillStatus.skillId}（不是 battleSpecialEffects 元素）。
 *
 * <h2>354 = ACScenePreparationStatusResp</h2>
 * <pre>
 * i32 RequestID | u8 Code | u16 StatusTag(=1) | ACBattlePreparationStatus
 * </pre>
 * 回放 32 帧：RequestID = 43..74 严格 +1；Code 恒 0；StatusTag 恒 1；正文与 306 同构。
 *
 * <h2>348 = ACBattleStepDn（payload = AutoChessBattleStepData）</h2>
 * <pre>
 * u32 seq | u32 duration | u16 nActions | nActions×{u8 operate | u16 nParams | nParams×u32}
 * </pre>
 * 回放 717 帧：seq = 0..716 严格 +1（10Hz tick）；duration 几乎恒 100（偶发 99/97/102/130/69 等）；
 * operate 只见 4 种：0x07(n=1)、0x08(n=3/4)、0x09(n=2)、0x14(n=9)。
 *
 * <h2>332 = ACBattleSpPreparationPickDn（SP_PREPARE 回合选人）</h2>
 * <pre>
 * u8 uidIndex | u8 choice(0..5) | u64 finTs(Unix 秒) | u8 currQueueIndex(1..4)
 * </pre>
 * 11B 的中间 8 字节是 Int64 finTs（高 4 字节恒 0），不是 u32 0 + u32 ts。
 * currQueueIndex = 该玩家在 specialPreparation.playersQueue 里的顺序（1 起）。
 *
 * <h2>366 = ACBattleBroadcastDn</h2>
 * <pre>
 * u8 uIdx | u16 broadcastIdCode | u16 nStrParams, nStrParams×str16 | u16 nIntParams, nIntParams×u32
 * </pre>
 * 回放 93 帧：nStrParams 恒 0；nIntParams ∈ {0,1,4}（对应 7/11/23B）。
 *
 * <h2>364 = ACBattleChatDn（表情/聊天广播）</h2>
 * <pre>
 * str16 uid（发包者）| str16 emoteId（emoticon_*）| str16 textId（autochess_battle_*）
 * </pre>
 *
 * <h2>UNKNOWN / 未经样本约束（写包时注意）</h2>
 * <ul>
 *   <li>306/354 的 {@code selfChoice} 非空编码：回放 88 帧全为空（占 2B）。本类按
 *       {@code optionsCnt u16 + options + (optionsCnt>0 ? id str16)} 处理；另一种可能是
 *       「u16 present 标记 + optionsCnt + options + id」——空样本下两者字节相同，非空时不同，<b>未验证</b>。</li>
 *   <li>306/354 的 {@code trapChess} 非空元素：回放恒 0 条；按 equipChess 同构的 6B（客户端 Read 证据）。</li>
 *   <li>306/354 的 {@code effectEnemies} 非空元素：回放恒 0 条；按客户端 Read 顺序
 *       {@code u32 | str16 | u8 | u32 | u8}（反汇编证据）。</li>
 *   <li>306/354 各字段的<b>业务语义</b>（如 effectStatus.instType/tag/values、battleSpecialEffects 的
 *       {@code allybuff_select_18/618}、bonds 的 stack 含义）未定；字段名取自客户端类，宽度已实测。</li>
 *   <li>348 的 operate 枚举名（ENEMY_KILLED/ENEMY_APPEAR/... 与 0x07/0x08/0x09/0x14 的对应）未证实；
 *       参数语义只有部分规律（0x08 第 3 参数 73..713 单调、0x09 = [98, 2..152]、0x14 为 3 组三元组）。</li>
 *   <li>366 的 broadcastIdCode 语义：0x0002 与商店等级时间轴吻合（强）；0x0012 参 = uIdx；
 *       0x0010 紧邻 302 kind=3；0x0001/0x000d/0x000f/0x0007/0x0008 语义未定。</li>
 *   <li>{@link #build306(AutoChessBattleContext.Ctx, int, int, int, int)} 便利重载的默认值
 *       （空商店 goods、空棋子/摆位、26 条 inactive bonds）只保证线格式合法，未经客户端实机验证；
 *       需要真实商店/棋盘时请填 {@link Prep} 再调用 {@link #build306(Prep)}。</li>
 * </ul>
 *
 * <p>本类只依赖 Netty ByteBuf、{@link AutoChessBattleContext} 与 {@link Op300}（读取盟约特效/商店升级价），
 * 不修改任何既有类。配套 Python 参考实现与回放校验脚本在 {@code work/tmp/ops/}。
 */
public final class AutoChessBattleFrames {

    public static final int OP_306 = 306;
    public static final int OP_348 = 348;
    public static final int OP_354 = 354;
    public static final int OP_332 = 332;
    public static final int OP_366 = 366;
    public static final int OP_364 = 364;

    /** 348 官方 tick 的默认 duration（毫秒，10Hz）。 */
    public static final int DEFAULT_STEP_DURATION = 100;

    private AutoChessBattleFrames() {
    }

    // =================================================================================
    // 模型
    // =================================================================================

    /** ACBattlePreparationStatus（306 正文 / 354 正文）。字段默认值只用于「从零构造」的便利场景。 */
    public static final class Prep {
        public int uidIndex = 1;
        public int hp = 25;
        public int round = 1;
        public Store store = new Store();
        public final List<CharChess> charChess = new ArrayList<>();
        public final List<EquipChess> equipChess = new ArrayList<>();
        public final List<EquipChess> trapChess = new ArrayList<>();
        public final List<PosUnit> positions = new ArrayList<>();
        public final List<Bond> bonds = new ArrayList<>();
        public SelfChoice selfChoice = new SelfChoice();
        public int maxDeploymentCnt = 8;
        public final List<EffectEnemy> effectEnemies = new ArrayList<>();
        public RoundAnalytics roundAnalytics = new RoundAnalytics();
        public final List<ProgressStatus> effectStatus = new ArrayList<>();
        public final List<Effect> battleSpecialEffects = new ArrayList<>();
        public PlayerSkill playerSkillStatus = new PlayerSkill();

        public Prep() {
        }
    }

    /** 354 外壳：i32 RequestID | u8 Code | u16 StatusTag(1) | Prep。 */
    public static final class PrepResp {
        public int requestId;
        public int code;
        public Prep prep = new Prep();

        public PrepResp() {
        }

        public PrepResp(int requestId, int code, Prep prep) {
            this.requestId = requestId;
            this.code = code;
            this.prep = prep == null ? new Prep() : prep;
        }
    }

    /** AutoChessBattleStoreInfo：d 8 字节头 + 5B goods + 1B refreshSeq。 */
    public static final class Store {
        public int level = 1;
        public int coin;
        public int upgradePrice;
        public int refreshPrice = 1;
        public int isSpecialGoods;
        public int freeRefreshCnt;
        public boolean specialRefresh;
        public final List<StoreGood> goods = new ArrayList<>();
        public int refreshSeq = 1;

        public Store() {
        }

        public Store(int level, int coin) {
            this.level = level;
            this.coin = coin;
        }
    }

    /** AutoChessBattleStoreGoodInfo（5B）。 */
    public static final class StoreGood {
        public int slotId;
        public int price;
        public int chessIdentifier;
        public boolean isFrozen;

        public StoreGood() {
        }

        public StoreGood(int slotId, int price, int chessIdentifier, boolean isFrozen) {
            this.slotId = slotId;
            this.price = price;
            this.chessIdentifier = chessIdentifier;
            this.isFrozen = isFrozen;
        }
    }

    /** AutoChessBattleCharChess（11B + 4×equipCnt）。 */
    public static final class CharChess {
        public int instId;
        public int[] equipInstIds = new int[0];
        public int chessIdentifier;
        public int bondMaxAdd;
        public int soldPrice;

        public CharChess() {
        }

        public CharChess(int instId, int chessIdentifier, int... equipInstIds) {
            this.instId = instId;
            this.chessIdentifier = chessIdentifier;
            this.equipInstIds = equipInstIds == null ? new int[0] : equipInstIds.clone();
        }
    }

    /** AutoChessBattleEquipOrTrapChess（6B，equipChess / trapChess 共用）。 */
    public static final class EquipChess {
        public int instId;
        public int chessIdentifier;

        public EquipChess() {
        }

        public EquipChess(int instId, int chessIdentifier) {
            this.instId = instId;
            this.chessIdentifier = chessIdentifier;
        }
    }

    /** AutoChessBattleChessPosUnitInfo（10B）：position = (x << 16) | y。 */
    public static final class PosUnit {
        public int instId;
        public int position;
        public int direction;
        public int chessType;

        public PosUnit() {
        }

        public PosUnit(int instId, int position, int direction, int chessType) {
            this.instId = instId;
            this.position = position;
            this.direction = direction;
            this.chessType = chessType;
        }
    }

    /** AutoChessBattleChessBondInfo（7B）。 */
    public static final class Bond {
        public boolean isActive;
        public int stackPersistCnt;
        public int stackTmpCnt;
        public int bondIdentifier;
        public int charCnt;

        public Bond() {
        }

        public Bond(int bondIdentifier, boolean isActive, int stackPersistCnt, int charCnt) {
            this.bondIdentifier = bondIdentifier;
            this.isActive = isActive;
            this.stackPersistCnt = stackPersistCnt;
            this.charCnt = charCnt;
        }
    }

    /** AutoChessBattleSpPrepareSlot（1 选项）。 */
    public static final class SpSlot {
        public String unitId = "";
        public int slotId;
        public int price;

        public SpSlot() {
        }

        public SpSlot(String unitId, int slotId, int price) {
            this.unitId = unitId == null ? "" : unitId;
            this.slotId = slotId;
            this.price = price;
        }
    }

    /** AutoChessBattleSelfChoiceInfo；options 为空时线上只有 u16 0（id 不出现）。 */
    public static final class SelfChoice {
        public final List<SpSlot> options = new ArrayList<>();
        public String id = "";
    }

    /** AutoChessBattleEffectEnemyInfo（变长；回放中恒 0 条，元素宽度来自客户端 Read）。 */
    public static final class EffectEnemy {
        public int effectInstId;
        public String enemyId = "";
        public int count;
        public int fixedPosition;
        public int coin;

        public EffectEnemy() {
        }
    }

    /** AutoChessBattleChessCountInfo（3B）。 */
    public static final class ChessCount {
        public int chessIdentifier;
        public int count;

        public ChessCount() {
        }

        public ChessCount(int chessIdentifier, int count) {
            this.chessIdentifier = chessIdentifier;
            this.count = count;
        }
    }

    /** AutoChessBattlePreparationRoundAnalytics：gained 列表 + coinCost u8。 */
    public static final class RoundAnalytics {
        public final List<ChessCount> chessGained = new ArrayList<>();
        public int coinCost;
    }

    /** AutoChessEffectProgressStatus：u32 instId | u8 instType | str16 tag | u16 n | n×u32。 */
    public static final class ProgressStatus {
        public int instId;
        public int instType;
        public String tag = "";
        public int[] values = new int[0];

        public ProgressStatus() {
        }

        public ProgressStatus(int instId, int instType, String tag, int... values) {
            this.instId = instId;
            this.instType = instType;
            this.tag = tag == null ? "" : tag;
            this.values = values == null ? new int[0] : values.clone();
        }
    }

    /** AutoChessBattleSpecialEffect：str16 effectId | u32 effectParam。 */
    public static final class Effect {
        public String effectId = "";
        public int effectParam;

        public Effect() {
        }

        public Effect(String effectId, int effectParam) {
            this.effectId = effectId == null ? "" : effectId;
            this.effectParam = effectParam;
        }
    }

    /** AutoChessPlayerSkillStatus：str16 skillId | bool | u8×4 | u32 | u32（串后 13B）。 */
    public static final class PlayerSkill {
        public String skillId = "";
        public boolean isActive = true;
        public int cost;
        public int usedCount;
        public int limitedCount;
        public int availableRound;
        public int unlockCurValue = 1;
        public int unlockTarValue = 1;

        public PlayerSkill() {
        }

        public PlayerSkill(String skillId, boolean isActive) {
            this.skillId = skillId == null ? "" : skillId;
            this.isActive = isActive;
        }
    }

    /** AutoChessBattleStepActionData：operate + 变长 u32 参数。 */
    public static final class StepAction {
        public int operate;
        public int[] params = new int[0];

        public StepAction() {
        }

        public StepAction(int operate, int... params) {
            this.operate = operate;
            this.params = params == null ? new int[0] : params.clone();
        }

        public static StepAction of(int operate, int... params) {
            return new StepAction(operate, params);
        }
    }

    /** 348 = AutoChessBattleStepData。 */
    public static final class Step {
        public int seq;
        public int duration = DEFAULT_STEP_DURATION;
        public final List<StepAction> actions = new ArrayList<>();

        public Step() {
        }

        public Step(int seq, int duration) {
            this.seq = seq;
            this.duration = duration;
        }
    }

    /** 332 = AutoChessBattleSceneSpPreparationPickDn 的 updateInfo。 */
    public static final class SpPick {
        public int uidIndex;
        public int choice;
        public long finTs;
        public int currQueueIndex;

        public SpPick() {
        }

        public SpPick(int uidIndex, int choice, int currQueueIndex, long finTs) {
            this.uidIndex = uidIndex;
            this.choice = choice;
            this.currQueueIndex = currQueueIndex;
            this.finTs = finTs;
        }
    }

    /** 366 = AutoChessBroadcast（uIdx, broadcastIdCode, strParams, intParams）。 */
    public static final class Broadcast {
        public int uIdx;
        public int broadcastIdCode;
        public final List<String> strParams = new ArrayList<>();
        public int[] intParams = new int[0];

        public Broadcast() {
        }

        public Broadcast(int uIdx, int broadcastIdCode, int... intParams) {
            this.uIdx = uIdx;
            this.broadcastIdCode = broadcastIdCode;
            this.intParams = intParams == null ? new int[0] : intParams.clone();
        }
    }

    /** 364 = AutoChessChatData（uid 发包者, emojiGroup, emojiId）。 */
    public static final class Chat {
        public String uid = "";
        public String emoteId = "";
        public String textId = "";

        public Chat() {
        }

        public Chat(String uid, String emoteId, String textId) {
            this.uid = uid == null ? "" : uid;
            this.emoteId = emoteId == null ? "" : emoteId;
            this.textId = textId == null ? "" : textId;
        }
    }

    // =================================================================================
    // 332：SP_PREPARE 选人确认
    // =================================================================================

    /**
     * 生成 332（SP_PREPARE 回合选人确认 / ACBattleSpPreparationPickDn），11B：
     * u8 uidIndex | u8 choice | u64 finTs | u8 currQueueIndex。
     *
     * @param uidIndex       1..4，选人的玩家
     * @param choice         0..5，选中的选项下标
     * @param currQueueIndex 1..4，该玩家在 specialPreparation.playersQueue 里的顺序
     * @param finTsSeconds   Unix 秒（两帧同回合应相同；官方值如 1794916105）
     */
    public static ByteBuf build332(int uidIndex, int choice, int currQueueIndex, long finTsSeconds) {
        ByteBuf b = Unpooled.buffer(11);
        write332(b, uidIndex, choice, currQueueIndex, finTsSeconds);
        return b;
    }

    /** 同 {@link #build332(int, int, int, long)}，finTs 取当前 Unix 秒。 */
    public static ByteBuf build332(int uidIndex, int choice, int currQueueIndex) {
        return build332(uidIndex, choice, currQueueIndex, System.currentTimeMillis() / 1000L);
    }

    private static void write332(ByteBuf b, int uidIndex, int choice, int currQueueIndex, long finTsSeconds) {
        wU8(b, uidIndex);
        wU8(b, choice);
        b.writeLong(finTsSeconds);
        wU8(b, currQueueIndex);
    }

    /** 严格解析 332（恰好 11B）。 */
    public static SpPick parse332(byte[] payload) {
        Rd r = new Rd(payload);
        SpPick d = new SpPick();
        d.uidIndex = r.u8();
        d.choice = r.u8();
        d.finTs = r.u64();
        d.currQueueIndex = r.u8();
        r.expectEnd("332");
        return d;
    }

    // =================================================================================
    // 364：表情/聊天广播
    // =================================================================================

    /**
     * 生成 364（ACBattleChatDn / AutoChessChatData）：3×str16。
     *
     * @param uid     发包者 uid 字符串
     * @param emoteId 表情组，如 {@code emoticon_autochess_basic_2}
     * @param textId  表情 id，如 {@code autochess_battle_playingcool}
     */
    public static ByteBuf build364(String uid, String emoteId, String textId) {
        ByteBuf b = Unpooled.buffer(64);
        wStr(b, uid);
        wStr(b, emoteId);
        wStr(b, textId);
        return b;
    }

    /** 严格解析 364（3 个 str16 必须正好到帧尾）。 */
    public static Chat parse364(byte[] payload) {
        Rd r = new Rd(payload);
        Chat d = new Chat();
        d.uid = r.str16();
        d.emoteId = r.str16();
        d.textId = r.str16();
        r.expectEnd("364");
        return d;
    }

    // =================================================================================
    // 366：ACBattleBroadcastDn
    // =================================================================================

    /**
     * 生成 366（ACBattleBroadcastDn / AutoChessBroadcast）：
     * u8 uIdx | u16 broadcastIdCode | u16 nStr | nStr×str16 | u16 nInt | nInt×u32。
     *
     * <p>官方回放里 nStr 恒 0。code 语义参考（见类注释）：0x0002=商店升级(参=新等级)，
     * 0x0012=玩家状态类(参=uIdx)，0x0010=无参(紧邻 302 kind=3)，0x0001=4 参棋子弹窗事件，
     * 0x000d/0x000f=1 个大整数，0x0007/0x0008=无参。
     */
    public static ByteBuf build366(int uIdx, int broadcastIdCode, int... intParams) {
        return build366(uIdx, broadcastIdCode, null, intParams);
    }

    /** 366（带 strParams 的通用形态；strParams 为空时与 {@link #build366(int, int, int...)} 等价）。 */
    public static ByteBuf build366(int uIdx, int broadcastIdCode, List<String> strParams, int... intParams) {
        ByteBuf b = Unpooled.buffer(16);
        wU8(b, uIdx);
        wU16(b, broadcastIdCode);
        int ns = strParams == null ? 0 : strParams.size();
        wU16(b, ns);
        if (strParams != null) {
            for (String s : strParams) {
                wStr(b, s);
            }
        }
        int[] ints = intParams == null ? new int[0] : intParams;
        wU16(b, ints.length);
        for (int v : ints) {
            b.writeInt(v);
        }
        return b;
    }

    /** 严格解析 366（strParams/intParams 全部消费完）。 */
    public static Broadcast parse366(byte[] payload) {
        Rd r = new Rd(payload);
        Broadcast d = new Broadcast();
        d.uIdx = r.u8();
        d.broadcastIdCode = r.u16();
        int ns = r.u16();
        for (int i = 0; i < ns; i++) {
            d.strParams.add(r.str16());
        }
        int ni = r.u16();
        int[] ints = new int[ni];
        for (int i = 0; i < ni; i++) {
            ints[i] = r.u32();
        }
        d.intParams = ints;
        r.expectEnd("366");
        return d;
    }

    // =================================================================================
    // 348：ACBattleStepDn
    // =================================================================================

    /** 348：空动作 tick（duration=100，10B），官方 tick 流里最常见的形态（123/717 帧）。 */
    public static ByteBuf build348(int seq) {
        return build348(seq, DEFAULT_STEP_DURATION, (List<StepAction>) null);
    }

    /** 348：seq + 时长 + 动作（可变参数写法，如 {@code build348(104, 100, step(0x07, 0x456))}）。 */
    public static ByteBuf build348(int seq, int duration, StepAction... actions) {
        return build348(seq, duration, actions == null ? null : Arrays.asList(actions));
    }

    /** 348：seq + 时长 + 动作列表。 */
    public static ByteBuf build348(int seq, int duration, List<StepAction> actions) {
        ByteBuf b = Unpooled.buffer(32);
        b.writeInt(seq);
        b.writeInt(duration);
        int n = actions == null ? 0 : actions.size();
        wU16(b, n);
        if (actions != null) {
            for (StepAction a : actions) {
                if (a == null) {
                    throw new IllegalArgumentException("348 action 不能为 null");
                }
                writeStepAction(b, a.operate, a.params);
            }
        }
        return b;
    }

    /**
     * 348：用 int[][] 传动作，每行 {@code {operate, param0, param1, ...}}。
     * 例：{@code build348(104, 99, new int[][]{{0x07, 0x456}, {0x08, 0x2dc69c, 2, 0x63}})}。
     */
    public static ByteBuf build348(int seq, int duration, int[][] actions) {
        ByteBuf b = Unpooled.buffer(32);
        b.writeInt(seq);
        b.writeInt(duration);
        int n = actions == null ? 0 : actions.length;
        wU16(b, n);
        if (actions != null) {
            for (int[] row : actions) {
                if (row == null || row.length == 0) {
                    throw new IllegalArgumentException("348 action 行不能为空（至少 1 个 operate）");
                }
                int[] ps = new int[row.length - 1];
                System.arraycopy(row, 1, ps, 0, ps.length);
                writeStepAction(b, row[0], ps);
            }
        }
        return b;
    }

    /** 348 动作简写：{@code step(0x09, 0x62, 0x02)}。 */
    public static StepAction step(int operate, int... params) {
        return new StepAction(operate, params);
    }

    private static void writeStepAction(ByteBuf b, int operate, int[] params) {
        wU8(b, operate);
        int n = params == null ? 0 : params.length;
        wU16(b, n);
        if (params != null) {
            for (int v : params) {
                b.writeInt(v);
            }
        }
    }

    /** 严格解析 348（seq | duration | actions 全部消费完；任何剩余字节都报错）。 */
    public static Step parse348(byte[] payload) {
        Rd r = new Rd(payload);
        Step d = new Step();
        d.seq = r.u32();
        d.duration = r.u32();
        int n = r.u16();
        for (int i = 0; i < n; i++) {
            StepAction a = new StepAction();
            a.operate = r.u8();
            int np = r.u16();
            int[] ps = new int[np];
            for (int k = 0; k < np; k++) {
                ps[k] = r.u32();
            }
            a.params = ps;
            d.actions.add(a);
        }
        r.expectEnd("348");
        return d;
    }

    // =================================================================================
    // 306 / 354：ACBattlePreparationStatus
    // =================================================================================

    /** 306 = ACBattlePreparationStatusDn（payload = Prep）。 */
    public static ByteBuf build306(Prep prep) {
        Prep st = prep == null ? new Prep() : prep;
        ByteBuf b = Unpooled.buffer(768);
        writePrep(b, st);
        return b;
    }

    /**
     * 306 便利重载：按本局上下文 + 当前回合生成一份「最小可用」快照。
     *
     * <p>取值：uidIndex/hp/shopLv/band 来自 {@code ctx.players[uidIndex-1]}（hp 原值、shopLv 夹到 1..6），
     * store.coin=coin、store.upgradePrice 取活动表 {@code shopLevelDataDict[mode][lv].initialUpgradePrice}、
     * refreshPrice=1、refreshSeq=1；bonds 写 26 条 inactive（bondIdentifier=1..26）；
     * playerSkillStatus.skillId = {@code Op300.bandEffectId(player.bandId)}、isActive=true、
     * unlockCurValue=unlockTarValue=1（与官方 88 帧一致）；商店 goods / charChess / equip / trap /
     * positions / effectStatus / battleSpecialEffects / roundAnalytics 留空。
     * 需要真实商店商品/棋盘时请构造 {@link Prep} 并调用 {@link #build306(Prep)}。
     */
    public static ByteBuf build306(AutoChessBattleContext.Ctx ctx, int uidIndex, int round, int coin, int maxDeployment) {
        return build306(prepFor(ctx, uidIndex, round, coin, maxDeployment));
    }

    /** 354 = ACScenePreparationStatusResp：i32 requestId | u8 code | u16 1 | Prep。 */
    public static ByteBuf build354(int requestId, int code, Prep prep) {
        Prep st = prep == null ? new Prep() : prep;
        ByteBuf b = Unpooled.buffer(768);
        b.writeInt(requestId);
        wU8(b, code);
        wU16(b, 1);
        writePrep(b, st);
        return b;
    }

    /** 354 便利重载：正文同 {@link #build306(AutoChessBattleContext.Ctx, int, int, int, int)}。 */
    public static ByteBuf build354(int requestId, int code, AutoChessBattleContext.Ctx ctx,
                                   int uidIndex, int round, int coin, int maxDeployment) {
        return build354(requestId, code, prepFor(ctx, uidIndex, round, coin, maxDeployment));
    }

    /** 严格解析 306（正文 = ACBattlePreparationStatus，必须正好消费完）。 */
    public static Prep parse306(byte[] payload) {
        Rd r = new Rd(payload);
        Prep st = readPrep(r);
        r.expectEnd("306");
        return st;
    }

    /** 严格解析 354（i32 RequestID | u8 Code | u16 tag=1 | Prep，必须正好消费完）。 */
    public static PrepResp parse354(byte[] payload) {
        Rd r = new Rd(payload);
        PrepResp d = new PrepResp();
        d.requestId = r.u32();
        d.code = r.u8();
        int tag = r.u16();
        if (tag != 1) {
            throw new IllegalArgumentException("354 StatusTag=" + tag + "（官方恒为 1）@" + (r.o - 2));
        }
        d.prep = readPrep(r);
        r.expectEnd("354");
        return d;
    }

    // ---- Prep 读写 ----------------------------------------------------------------

    private static Prep readPrep(Rd r) {
        Prep st = new Prep();

        // 1..3: uidIndex / hp / round
        st.uidIndex = r.u8();
        st.hp = r.i16();
        st.round = r.u8();

        // 4: store（单个对象，不是列表）
        Store store = st.store;
        store.level = r.u8();
        store.coin = r.u8();
        store.upgradePrice = r.u8();
        store.refreshPrice = r.u8();
        store.isSpecialGoods = r.u8();
        store.freeRefreshCnt = r.i8();
        store.specialRefresh = r.bool();
        int goodsCnt = r.u16();
        for (int i = 0; i < goodsCnt; i++) {
            StoreGood g = new StoreGood();
            g.slotId = r.u8();
            g.price = r.u8();
            g.chessIdentifier = r.i16();
            g.isFrozen = r.bool();
            store.goods.add(g);
        }
        store.refreshSeq = r.u8();

        // 5: charChess
        int nChar = r.u16();
        for (int i = 0; i < nChar; i++) {
            CharChess c = new CharChess();
            c.instId = r.u32();
            int nEquip = r.u16();
            int[] eq = new int[nEquip];
            for (int k = 0; k < nEquip; k++) {
                eq[k] = r.u32();
            }
            c.equipInstIds = eq;
            c.chessIdentifier = r.i16();
            c.bondMaxAdd = r.i16();
            c.soldPrice = r.u8();
            st.charChess.add(c);
        }

        // 6: equipChess；7: trapChess（同构）
        readEquipTrap(r, st.equipChess);
        readEquipTrap(r, st.trapChess);

        // 8: positions
        int nPos = r.u16();
        for (int i = 0; i < nPos; i++) {
            PosUnit p = new PosUnit();
            p.instId = r.u32();
            p.position = r.u32();
            p.direction = r.u8();
            p.chessType = r.u8();
            st.positions.add(p);
        }

        // 9: bonds
        int nBond = r.u16();
        for (int i = 0; i < nBond; i++) {
            Bond bd = new Bond();
            bd.isActive = r.bool();
            bd.stackPersistCnt = r.i16();
            bd.stackTmpCnt = r.i16();
            bd.bondIdentifier = r.u8();
            bd.charCnt = r.u8();
            st.bonds.add(bd);
        }

        // 10: selfChoice（空时只占 u16 0；id 仅在 options 非空时出现 —— 非空编码未经样本验证）
        SelfChoice sc = st.selfChoice;
        int nOpt = r.u16();
        for (int i = 0; i < nOpt; i++) {
            SpSlot sl = new SpSlot();
            sl.unitId = r.str16();
            sl.slotId = r.u8();
            sl.price = r.u8();
            sc.options.add(sl);
        }
        if (nOpt > 0) {
            sc.id = r.str16();
        }

        // 11: maxDeploymentCnt
        st.maxDeploymentCnt = r.u8();

        // 12: effectEnemies（回放恒 0 条；元素按客户端 Read：u32 | str16 | u8 | u32 | u8）
        int nEffEnemy = r.u16();
        for (int i = 0; i < nEffEnemy; i++) {
            EffectEnemy e = new EffectEnemy();
            e.effectInstId = r.u32();
            e.enemyId = r.str16();
            e.count = r.u8();
            e.fixedPosition = r.u32();
            e.coin = r.u8();
            st.effectEnemies.add(e);
        }

        // 13: roundAnalytics：gained 列表 + coinCost u8
        RoundAnalytics ra = st.roundAnalytics;
        int nGained = r.u16();
        for (int i = 0; i < nGained; i++) {
            ChessCount cc = new ChessCount();
            cc.chessIdentifier = r.i16();
            cc.count = r.u8();
            ra.chessGained.add(cc);
        }
        ra.coinCost = r.u8();

        // 14: effectStatus：progressStatuses 列表
        int nStatus = r.u16();
        for (int i = 0; i < nStatus; i++) {
            ProgressStatus p = new ProgressStatus();
            p.instId = r.u32();
            p.instType = r.u8();
            p.tag = r.str16();
            int nv = r.u16();
            int[] vals = new int[nv];
            for (int k = 0; k < nv; k++) {
                vals[k] = r.u32();
            }
            p.values = vals;
            st.effectStatus.add(p);
        }

        // 15: battleSpecialEffects：str16 effectId + u32 effectParam
        int nSp = r.u16();
        for (int i = 0; i < nSp; i++) {
            Effect e = new Effect();
            e.effectId = r.str16();
            e.effectParam = r.u32();
            st.battleSpecialEffects.add(e);
        }

        // 16: playerSkillStatus：str16 skillId + bool + 4×u8 + 2×u32（串后 13B）
        PlayerSkill ps = st.playerSkillStatus;
        ps.skillId = r.str16();
        ps.isActive = r.bool();
        ps.cost = r.u8();
        ps.usedCount = r.u8();
        ps.limitedCount = r.u8();
        ps.availableRound = r.u8();
        ps.unlockCurValue = r.u32();
        ps.unlockTarValue = r.u32();

        return st;
    }

    private static void readEquipTrap(Rd r, List<EquipChess> out) {
        int n = r.u16();
        for (int i = 0; i < n; i++) {
            EquipChess e = new EquipChess();
            e.instId = r.u32();
            e.chessIdentifier = r.i16();
            out.add(e);
        }
    }

    private static void writePrep(ByteBuf b, Prep st) {
        wU8(b, st.uidIndex);
        wI16(b, st.hp);
        wU8(b, st.round);

        // store
        Store store = st.store == null ? new Store() : st.store;
        wU8(b, store.level);
        wU8(b, store.coin);
        wU8(b, store.upgradePrice);
        wU8(b, store.refreshPrice);
        wU8(b, store.isSpecialGoods);
        wI8(b, store.freeRefreshCnt);
        b.writeByte(store.specialRefresh ? 1 : 0);
        wU16(b, store.goods.size());
        for (StoreGood g : store.goods) {
            wU8(b, g.slotId);
            wU8(b, g.price);
            wI16(b, g.chessIdentifier);
            b.writeByte(g.isFrozen ? 1 : 0);
        }
        wU8(b, store.refreshSeq);

        // charChess
        wU16(b, st.charChess.size());
        for (CharChess c : st.charChess) {
            b.writeInt(c.instId);
            int[] eq = c.equipInstIds == null ? new int[0] : c.equipInstIds;
            wU16(b, eq.length);
            for (int v : eq) {
                b.writeInt(v);
            }
            wI16(b, c.chessIdentifier);
            wI16(b, c.bondMaxAdd);
            wU8(b, c.soldPrice);
        }

        // equipChess / trapChess
        writeEquipTrap(b, st.equipChess);
        writeEquipTrap(b, st.trapChess);

        // positions
        wU16(b, st.positions.size());
        for (PosUnit p : st.positions) {
            b.writeInt(p.instId);
            b.writeInt(p.position);
            wU8(b, p.direction);
            wU8(b, p.chessType);
        }

        // bonds
        wU16(b, st.bonds.size());
        for (Bond bd : st.bonds) {
            b.writeByte(bd.isActive ? 1 : 0);
            wI16(b, bd.stackPersistCnt);
            wI16(b, bd.stackTmpCnt);
            wU8(b, bd.bondIdentifier);
            wU8(b, bd.charCnt);
        }

        // selfChoice：空时只有 u16 0；非空时 options + id
        SelfChoice sc = st.selfChoice == null ? new SelfChoice() : st.selfChoice;
        wU16(b, sc.options.size());
        for (SpSlot sl : sc.options) {
            wStr(b, sl.unitId);
            wU8(b, sl.slotId);
            wU8(b, sl.price);
        }
        if (!sc.options.isEmpty()) {
            wStr(b, sc.id);
        }

        // maxDeploymentCnt
        wU8(b, st.maxDeploymentCnt);

        // effectEnemies
        wU16(b, st.effectEnemies.size());
        for (EffectEnemy e : st.effectEnemies) {
            b.writeInt(e.effectInstId);
            wStr(b, e.enemyId);
            wU8(b, e.count);
            b.writeInt(e.fixedPosition);
            wU8(b, e.coin);
        }

        // roundAnalytics
        RoundAnalytics ra = st.roundAnalytics == null ? new RoundAnalytics() : st.roundAnalytics;
        wU16(b, ra.chessGained.size());
        for (ChessCount cc : ra.chessGained) {
            wI16(b, cc.chessIdentifier);
            wU8(b, cc.count);
        }
        wU8(b, ra.coinCost);

        // effectStatus
        wU16(b, st.effectStatus.size());
        for (ProgressStatus p : st.effectStatus) {
            b.writeInt(p.instId);
            wU8(b, p.instType);
            wStr(b, p.tag);
            int[] vals = p.values == null ? new int[0] : p.values;
            wU16(b, vals.length);
            for (int v : vals) {
                b.writeInt(v);
            }
        }

        // battleSpecialEffects
        wU16(b, st.battleSpecialEffects.size());
        for (Effect e : st.battleSpecialEffects) {
            wStr(b, e.effectId);
            b.writeInt(e.effectParam);
        }

        // playerSkillStatus
        PlayerSkill ps = st.playerSkillStatus == null ? new PlayerSkill() : st.playerSkillStatus;
        wStr(b, ps.skillId);
        b.writeByte(ps.isActive ? 1 : 0);
        wU8(b, ps.cost);
        wU8(b, ps.usedCount);
        wU8(b, ps.limitedCount);
        wU8(b, ps.availableRound);
        b.writeInt(ps.unlockCurValue);
        b.writeInt(ps.unlockTarValue);
    }

    private static void writeEquipTrap(ByteBuf b, List<EquipChess> list) {
        wU16(b, list == null ? 0 : list.size());
        if (list != null) {
            for (EquipChess e : list) {
                b.writeInt(e.instId);
                wI16(b, e.chessIdentifier);
            }
        }
    }

    // =================================================================================
    // 便利：按战斗上下文生成 Prep 默认值
    // =================================================================================

    /** 1..4 的 uidIndex → ctx.players 下标。 */
    private static AutoChessBattleContext.Player playerOf(AutoChessBattleContext.Ctx ctx, int uidIndex) {
        if (ctx == null || ctx.players == null) {
            return null;
        }
        int i = uidIndex - 1;
        return i >= 0 && i < ctx.players.size() ? ctx.players.get(i) : null;
    }

    /**
     * 生成 {@link #build306(AutoChessBattleContext.Ctx, int, int, int, int)} 使用的默认 Prep。
     * 默认值见该重载注释；所有字段都是 public，调用方可直接改完再 build。
     */
    public static Prep prepFor(AutoChessBattleContext.Ctx ctx, int uidIndex, int round, int coin, int maxDeployment) {
        Prep st = new Prep();
        st.uidIndex = uidIndex;
        st.round = round;
        AutoChessBattleContext.Player pl = playerOf(ctx, uidIndex);
        st.hp = pl != null ? pl.hp : 25;

        int lv = pl != null ? pl.shopLv : 1;
        if (lv < 1) {
            lv = 1;
        }
        if (lv > 6) {
            lv = 6;
        }
        st.store.level = lv;
        st.store.coin = coin;
        st.store.upgradePrice = shopUpgradePrice(ctx == null ? null : ctx.modeId, lv);
        st.store.refreshPrice = 1;
        st.store.refreshSeq = 1;
        st.maxDeploymentCnt = maxDeployment;

        // 26 条盟约（bondIdentifier 1..26），默认全部未激活；客户端按 bondIdentifier 取值，顺序不敏感
        for (int id = 1; id <= 26; id++) {
            st.bonds.add(new Bond(id, false, 0, 0));
        }

        // 盟约特效：aceffect_band_*（官方 88 帧里 playerSkillStatus 的 13B 尾巴恒为
        // isActive=1,cost/used/limited/available=0,unlockCur={1},unlockTar={1}）
        String eff = pl == null ? "" : Op300.bandEffectId(pl.bandId);
        st.playerSkillStatus.skillId = eff == null ? "" : eff;
        st.playerSkillStatus.isActive = true;
        st.playerSkillStatus.cost = 0;
        st.playerSkillStatus.usedCount = 0;
        st.playerSkillStatus.limitedCount = 0;
        st.playerSkillStatus.availableRound = 0;
        st.playerSkillStatus.unlockCurValue = 1;
        st.playerSkillStatus.unlockTarValue = 1;
        return st;
    }

    // =================================================================================
    // 自检：解析 → 重建 → 逐字节比较（与 Python acp_ops.py 的 round-trip 等价）
    // =================================================================================

    /**
     * 统一自检：{@code op ∈ {306,348,354,332,366,364}}，payload 为帧正文（不含 8B 帧头）。
     *
     * @return 解析成功、且重建结果与 payload 逐字节相同 → true；任何异常/不一致 → false
     */
    public static boolean selfCheck(int op, byte[] payload) {
        if (payload == null) {
            return false;
        }
        try {
            switch (op) {
                case OP_306: {
                    Prep st = parse306(payload);
                    return Arrays.equals(payload, bytes(build306(st)));
                }
                case OP_348: {
                    Step st = parse348(payload);
                    return Arrays.equals(payload, bytes(build348(st.seq, st.duration, st.actions)));
                }
                case OP_354: {
                    PrepResp r = parse354(payload);
                    return Arrays.equals(payload, bytes(build354(r.requestId, r.code, r.prep)));
                }
                case OP_332: {
                    SpPick p = parse332(payload);
                    return Arrays.equals(payload, bytes(build332(p.uidIndex, p.choice, p.currQueueIndex, p.finTs)));
                }
                case OP_366: {
                    Broadcast b = parse366(payload);
                    return Arrays.equals(payload, bytes(build366(b.uIdx, b.broadcastIdCode, b.strParams, b.intParams)));
                }
                case OP_364: {
                    Chat c = parse364(payload);
                    return Arrays.equals(payload, bytes(build364(c.uid, c.emoteId, c.textId)));
                }
                default:
                    return false;
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** 自检（ByteBuf 版，不消费调用方 readerIndex、不释放调用方 buffer）。 */
    public static boolean selfCheck(int op, ByteBuf payload) {
        if (payload == null) {
            return false;
        }
        try {
            return selfCheck(op, ByteBufUtil.getBytes(payload));
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean selfCheck306(byte[] payload) {
        return selfCheck(OP_306, payload);
    }

    public static boolean selfCheck348(byte[] payload) {
        return selfCheck(OP_348, payload);
    }

    public static boolean selfCheck354(byte[] payload) {
        return selfCheck(OP_354, payload);
    }

    public static boolean selfCheck332(byte[] payload) {
        return selfCheck(OP_332, payload);
    }

    public static boolean selfCheck366(byte[] payload) {
        return selfCheck(OP_366, payload);
    }

    public static boolean selfCheck364(byte[] payload) {
        return selfCheck(OP_364, payload);
    }

    /** 取 ByteBuf 可读字节并释放（仅用于自检内部或调用方明确要丢弃 buffer 时）。 */
    private static byte[] bytes(ByteBuf b) {
        try {
            return ByteBufUtil.getBytes(b);
        } finally {
            if (b.refCnt() > 0) {
                b.release();
            }
        }
    }

    // =================================================================================
    // 商店升级价（读活动表；失败返回 0，不抛异常）
    // =================================================================================

    private static volatile com.alibaba.fastjson.JSONObject SHOP_LEVELS = null;

    private static com.alibaba.fastjson.JSONObject shopLevels() {
        com.alibaba.fastjson.JSONObject t = SHOP_LEVELS;
        if (t != null) {
            return t;
        }
        synchronized (AutoChessBattleFrames.class) {
            if (SHOP_LEVELS != null) {
                return SHOP_LEVELS;
            }
            com.alibaba.fastjson.JSONObject out = null;
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                com.alibaba.fastjson.JSONObject root = com.alibaba.fastjson.JSON.parseObject(
                        new String(java.nio.file.Files.readAllBytes(p), StandardCharsets.UTF_8));
                com.alibaba.fastjson.JSONObject act = root == null ? null : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    String bestKey = null;
                    for (String k : act.keySet()) {
                        if (bestKey == null || k.compareTo(bestKey) > 0) {
                            bestKey = k;
                        }
                    }
                    com.alibaba.fastjson.JSONObject best = bestKey == null ? null : act.getJSONObject(bestKey);
                    out = best == null ? null : best.getJSONObject("shopLevelDataDict");
                }
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess][battle] 读取 shopLevelDataDict 失败（升级价按 0 写）: " + e);
            }
            SHOP_LEVELS = out == null ? new com.alibaba.fastjson.JSONObject(true) : out;
            return SHOP_LEVELS;
        }
    }

    /** shopLevelDataDict[mode][level].initialUpgradePrice；取不到返回 0。 */
    private static int shopUpgradePrice(String modeId, int level) {
        try {
            com.alibaba.fastjson.JSONObject dict = shopLevels();
            if (dict == null || dict.isEmpty()) {
                return 0;
            }
            com.alibaba.fastjson.JSONObject mode = dict.getJSONObject(AutoChessBattleContext.normMode(modeId));
            if (mode == null) {
                mode = dict.getJSONObject("mode_multi_funny");
            }
            if (mode == null) {
                return 0;
            }
            com.alibaba.fastjson.JSONObject lv = mode.getJSONObject(String.valueOf(level));
            if (lv == null) {
                return 0;
            }
            int v = lv.getIntValue("initialUpgradePrice");
            return v > 0 && v < 256 ? v : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    // =================================================================================
    // 底层读写
    // =================================================================================

    /** 大端只读游标；任何越界/非法值都抛 IllegalArgumentException（自检据此判 false）。 */
    private static final class Rd {
        private final byte[] p;
        private int o;

        Rd(byte[] p) {
            this.p = p == null ? new byte[0] : p;
        }

        int left() {
            return p.length - o;
        }

        private void need(int n) {
            if (n < 0 || o + n > p.length) {
                throw new IllegalArgumentException("帧数据越界：需要 " + n + "B，剩 " + left() + "B @" + o);
            }
        }

        int u8() {
            need(1);
            return p[o++] & 0xFF;
        }

        int i8() {
            need(1);
            return p[o++];
        }

        int u16() {
            need(2);
            int v = ((p[o] & 0xFF) << 8) | (p[o + 1] & 0xFF);
            o += 2;
            return v;
        }

        int i16() {
            need(2);
            short v = (short) (((p[o] & 0xFF) << 8) | (p[o + 1] & 0xFF));
            o += 2;
            return v;
        }

        int u32() {
            need(4);
            int v = ((p[o] & 0xFF) << 24) | ((p[o + 1] & 0xFF) << 16)
                    | ((p[o + 2] & 0xFF) << 8) | (p[o + 3] & 0xFF);
            o += 4;
            return v;
        }

        long u64() {
            need(8);
            long hi = u32() & 0xFFFFFFFFL;
            long lo = u32() & 0xFFFFFFFFL;
            return (hi << 32) | lo;
        }

        boolean bool() {
            int at = o;
            int v = u8();
            if (v != 0 && v != 1) {
                throw new IllegalArgumentException("bool 字段取值 " + v + "（期望 0/1）@" + at);
            }
            return v == 1;
        }

        String str16() {
            int at = o;
            int n = u16();
            need(n);
            String s = utf8(p, o, n);
            o += n;
            if (s == null) {
                throw new IllegalArgumentException("str16 不是合法 UTF-8 @" + at + " len=" + n);
            }
            return s;
        }

        void expectEnd(String what) {
            if (o != p.length) {
                throw new IllegalArgumentException(what + " 帧未正好消费完：剩 " + (p.length - o)
                        + "B（已消费 " + o + "/" + p.length + "）");
            }
        }
    }

    /** 严格 UTF-8 解码；失败返回 null（由调用方抛错，避免替换字符掩盖错位）。 */
    private static String utf8(byte[] b, int off, int len) {
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(b, off, len)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static void wU8(ByteBuf b, int v) {
        if (v < 0 || v > 0xFF) {
            throw new IllegalArgumentException("u8 越界: " + v);
        }
        b.writeByte(v);
    }

    private static void wI8(ByteBuf b, int v) {
        if (v < -128 || v > 127) {
            throw new IllegalArgumentException("i8 越界: " + v);
        }
        b.writeByte(v & 0xFF);
    }

    private static void wU16(ByteBuf b, int v) {
        if (v < 0 || v > 0xFFFF) {
            throw new IllegalArgumentException("u16 越界: " + v);
        }
        b.writeShort(v);
    }

    private static void wI16(ByteBuf b, int v) {
        if (v < -32768 || v > 32767) {
            throw new IllegalArgumentException("i16 越界: " + v);
        }
        b.writeShort(v & 0xFFFF);
    }

    private static void wStr(ByteBuf b, String s) {
        byte[] raw = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        if (raw.length > 0xFFFF) {
            throw new IllegalArgumentException("str16 长度越界: " + raw.length);
        }
        b.writeShort(raw.length);
        b.writeBytes(raw);
    }
}
