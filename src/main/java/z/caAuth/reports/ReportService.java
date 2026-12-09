package z.caAuth.reports;

import z.caAuth.CaAuth;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.admin.AdminAccounts;
import z.caAuth.bots.discord.DiscordModeration;
import z.caAuth.config.ReportsConfig;
import z.caAuth.reports.ReportTransport.Choice;
import z.caAuth.reports.ReportTransport.View;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


public final class ReportService implements AutoCloseable {
    public static final String PREFIX = "rp:";
    private final CaAuth plugin;
    private final AccountManager accounts;
    private final AdminAccounts admins;
    private final ReportStore store;
    private final FlectoneReportsHook hook;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "CaAuth-reports");
        t.setDaemon(true);
        return t;
    });
    private final Map<BindingType, ReportTransport> transports = new ConcurrentHashMap<>();
    private record Pending(long id,String action,long seconds,String reason) {}
    private final Map<String,Pending> pending = new HashMap<>();
    private final Map<String, Input> inputs = new HashMap<>();
    private volatile ReportsConfig config;
    private volatile boolean stopped;
    private volatile long closedCount;
    private record Input(long report, String action, long expires) {}
    public record Upload(String name, int size, Callable<byte[]> download) {}

    public ReportService(CaAuth plugin, AccountManager accounts, AdminAccounts admins, ReportsConfig config,
                         DiscordModeration discordModeration) {
        this.plugin = plugin;
        this.accounts = accounts;
        this.admins = admins;
        this.config = config;
        this.hook = new FlectoneReportsHook(plugin, discordModeration);
        try {
            config.validateLimits();
            this.store = new ReportStore(plugin.getDataFolder().toPath().resolve("db/reports.db"));
            recoverStuckReports();
            refreshClosedCount();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot open reports database", e);
        }
        worker.scheduleWithFixedDelay(this::flushQuietly, 15, 30, TimeUnit.SECONDS);
    }

    private void recoverStuckReports() {
        try {
            int creating = store.update("UPDATE reports SET status='DRAFT', ticket='' WHERE status='CREATING'");
            int deciding = store.update("UPDATE reports SET status='OPEN' WHERE status='DECIDING'");
            if (creating > 0 || deciding > 0) {
                plugin.getLogger().info("Восстановлено зависших репортов: CREATING=" + creating + ", DECIDING=" + deciding);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Не удалось восстановить зависшие репорты: " + e.getMessage());
        }
    }

    public ReportsConfig config() { return config; }
    public void reload(ReportsConfig next) { next.validateLimits(); config = next; }
    public void register(BindingType type, ReportTransport transport) { if(type!=BindingType.DISCORD) throw new IllegalArgumentException("Reports support Discord only"); transports.put(type, transport); }
    public void unregister(BindingType type, ReportTransport transport) { transports.remove(type, transport); }
    public boolean isAdmin(BindingType type, String user) { return type==BindingType.DISCORD && admins.isAdmin(type, user); }
    public void learn(BindingType type, String user, String name) { admins.learn(type, user, name); }
    public String notificationLabel(BindingType type,String user) { return text(admins.isNotifying(type,user)?"notifyOn":"notifyOff"); }
    public String menuLabel() { return z.caAuth.util.CountedButtonLabel.format(text("list"),closedCount); }

    private void refreshClosedCount() {
        try { closedCount=store.scalar("SELECT count(*) FROM reports WHERE platform='DISCORD' AND status IN ('ACCEPTED','REJECTED')"); }
        catch(Exception error) { plugin.getLogger().warning("Report count refresh failed: "+error.getClass().getSimpleName()); }
    }

    public String text(String key) { return config.text(key); }
    public Choice choice(String key, String action) { return new Choice(text(key), PREFIX + action); }
    public View publication() { return new View(text("publish"), List.of(choice("create", "new"))).at("publication"); }

    public void discordForm(String user,String channel,String offender,String description,String incidentTime,Consumer<View> reply) {
        execute(reply,()-> {
            if(!config.enabled) { reply.accept(view("unavailable")); return; }
            if(channel.isBlank() || !channel.equals(config.discordChannelId)) { reply.accept(view("discordChannelOnly")); return; }
            if(!offender.matches("[A-Za-z0-9_]{3,16}") || description.isBlank() || description.length()>config.maxDescriptionLength || hasControls(description)) { reply.accept(view("invalid")); return; }
            if(incidentTime.isBlank() || incidentTime.length()>100 || hasControls(incidentTime)) { reply.accept(view("incidentTimeRequired")); return; }
            if(accounts.getPlayerByBinding(BindingType.DISCORD,user)==null) throw new SecurityException();
            if(!accounts.isNameBound(offender)) {
                reply.accept(new View(format("offenderNotBound",null,Map.of("offender",offender)),List.of()).at("error"));
                return;
            }
            start(BindingType.DISCORD,user,ignored -> {});
            Report draft=draft(BindingType.DISCORD,user);
            if(draft==null) { reply.accept(view("limit")); return; }
            requireOwner(draft,BindingType.DISCORD,user);
            store.update("UPDATE reports SET offender=?,description=?,incident_time=?,status='CREATING' WHERE id=? AND status='DRAFT'",offender,description,incidentTime,draft.id());
            Report creating=store.find(draft.id());
            Report opened;
            try {
                View summary=new View(format("ticketInitial",creating,Map.of()),List.of(choice("accept","accept:"+creating.id()),choice("reject","reject:"+creating.id())),store.evidence(creating.id())).at("details");
                opened=ReportTicketCreator.create(store,transport(BindingType.DISCORD),creating,summary,admins.ids(BindingType.DISCORD),()-> {
                    for(String admin:admins.ids(BindingType.DISCORD))
                        if(notifying(BindingType.DISCORD,admin)) store.queue(BindingType.DISCORD,admin,creating.id(),"new");
                });
            } catch(Exception error) {
                plugin.getLogger().warning("Report #"+creating.id()+" ticket creation failed: "+error.getClass().getSimpleName());
                reply.accept(view("ticketCreationFailed")); return;
            }
            reply.accept(new View(format("ticketCreated",opened,Map.of("channel",opened.ticket())),List.of()).at("submitted"));
            flushQuietly();
        });
    }

    public void ticketEvidence(String channel,String user,List<Upload> uploads,Consumer<String> banNotice,Consumer<View> failure) {
        execute(failure,()-> {
            if(!config.enabled || uploads.isEmpty()) return;
            List<Report> matching=store.query("SELECT * FROM reports WHERE ticket=? AND platform='DISCORD' AND status='OPEN' LIMIT 1",channel);
            if(matching.isEmpty()) return;
            String ban = plugin.botBan(BindingType.DISCORD, user);
            if (ban != null) {
                banNotice.accept(ban);
                return;
            }
            Report report=matching.getFirst();
            if(isReporter(report,BindingType.DISCORD,user)) requireOwner(report,BindingType.DISCORD,user); else requireAdmin(BindingType.DISCORD,user);
            saveEvidence(report,uploads);
        });
    }

    private void saveEvidence(Report report,List<Upload> uploads) throws Exception {
        long count=store.scalar("SELECT count(*) FROM report_evidence WHERE report=?",report.id());
        if(count+uploads.size()>config.maxAttachments) throw new IllegalArgumentException();
        long total=store.scalar("SELECT coalesce(sum(length(data)),0) FROM report_evidence");
        List<ReportStore.Evidence> files=new ArrayList<>();
        for(Upload upload:uploads) {
            if(upload.size()<1 || upload.size()>config.maxAttachmentBytes) throw new IllegalArgumentException();
            byte[] bytes=upload.download().call();
            if(bytes.length<1 || bytes.length>config.maxAttachmentBytes || (total+=bytes.length)>config.maxStorageBytes) throw new IllegalArgumentException();
            files.add(new ReportStore.Evidence(0,safeFilename(upload.name()),bytes));
        }
        store.transaction(()-> { for(var file:files) store.update("INSERT INTO report_evidence(report,name,data) VALUES(?,?,?)",report.id(),file.name(),file.bytes()); });
    }

    public void action(BindingType type, String user, String moderatorName, String action, Consumer<View> reply) {
        execute(reply, () -> {
            if(type!=BindingType.DISCORD) { reply.accept(view("discordChannelOnly")); return; }
            if(action.equals("rp:notify")) {
                requireAdmin(type,user);
                admins.toggleNotifying(type,user);
                reply.accept(new View(notificationLabel(type,user),List.of(choice(admins.isNotifying(type,user)?"notifyOn":"notifyOff","notify"))).at("notification")); return;
            }
            if (!config.enabled) { reply.accept(view("unavailable")); return; }
            String[] parts = action.split(":", -1);
            if (parts.length < 2 || !parts[0].equals("rp")) { reply.accept(view("stale")); return; }
            String command = parts[1];
            inputs.remove(key(type,user));
            if(!command.equals("confirm")) pending.remove(key(type,user));
            if (command.equals("menu")) { reply.accept(publication()); return; }
            if(java.util.Set.of("new","resume","submit","cancel").contains(command)) { reply.accept(view("discordChannelOnly")); return; }
            if (command.equals("list")) { requireAdmin(type, user); list(type, user, parts.length > 2 ? number(parts[2]) : 0, reply); return; }
            if (command.equals("notify")) {
                requireAdmin(type,user);
                admins.toggleNotifying(type,user);
                list(type,user,0,reply); return;
            }
            if (parts.length < 3) { reply.accept(view("stale")); return; }
            Report report = store.find(number(parts[2]));
            if (report == null || report.platform()!=BindingType.DISCORD) { reply.accept(view("stale")); return; }
            requireAdmin(type,user);
            if (command.equals("view")) { if(report.status().equals("CANCELLED")) reply.accept(view("stale")); else reply.accept(details(report)); return; }
            if (!report.open()) { reply.accept(view("stale")); return; }
            switch(command) {
                case "reason-entry" -> {
                    if(parts.length!=5 || !Set.of("BAN","MUTE","WARN").contains(parts[3])) throw new IllegalArgumentException();
                    long seconds=Long.parseLong(parts[4]);
                    if(seconds<1 || seconds>config.maxDurationSeconds) throw new IllegalArgumentException();
                    reasonPrompt(type,user,report,parts[3],seconds,reply);
                }
                case "confirm" -> {
                    Pending intent=pending.remove(key(type,user));
                    if(intent==null || intent.id()!=report.id()) { reply.accept(view("stale")); return; }
                    decide(type,user,report,intent.action(),intent.seconds(),intent.reason(),moderatorName,reply);
                }
                case "accept" -> reply.accept(new View(format("choose",report,Map.of()),List.of(
                        choice("ban","punish:"+report.id()+":BAN"),choice("mute","punish:"+report.id()+":MUTE"),
                        choice("warn","punish:"+report.id()+":WARN"),choice("skip","decide:"+report.id()+":SKIP:0"),choice("back","view:"+report.id()))).at("punishment"));
                case "reject" -> reply.accept(new View(format("rejectConfirm",report,Map.of()),List.of(choice("reject","reject-final:"+report.id()),choice("back","view:"+report.id()))).at("rejection"));
                case "reject-final" -> decide(type,user,report,"REJECT",0,reply);
                case "punish" -> {
                    if((parts.length!=4 && parts.length!=5) || !Set.of("BAN","MUTE","WARN").contains(parts[3])) { reply.accept(view("invalid")); return; }
                    int page=parts.length==5?Integer.parseInt(parts[4]):0;
                    int size=Math.max(1,config.buttonsPerRow("duration",type)*5-4);
                    if(page<0 || page>Math.max(0,(config.punishmentDurations.size()-1)/size)) throw new IllegalArgumentException();
                    String base="decide:"+report.id()+":"+parts[3]+":";
                    List<Choice> buttons = new ArrayList<>();
                    for(String duration:config.punishmentDurations.subList(page*size,Math.min((page+1)*size,config.punishmentDurations.size()))) buttons.add(new Choice(config.durationLabels.getOrDefault(duration,duration),PREFIX+base+duration));
                    if(page>0) buttons.add(choice("previous","punish:"+report.id()+":"+parts[3]+":"+(page-1)));
                    if((page+1)*size<config.punishmentDurations.size()) buttons.add(choice("next","punish:"+report.id()+":"+parts[3]+":"+(page+1)));
                    buttons.add(choice("custom","custom:"+report.id()+":"+parts[3]));
                    buttons.add(choice("back","accept:"+report.id()));
                    reply.accept(new View(format("duration",report,Map.of()),buttons).at("duration"));
                }
                case "custom" -> {
                    if(parts.length!=4 || !Set.of("BAN","MUTE","WARN").contains(parts[3])) { reply.accept(view("invalid")); return; }
                    inputs.put(key(type,user),new Input(report.id(),parts[3],System.currentTimeMillis()+300_000));
                    reply.accept(new View(format("duration",report,Map.of()),List.of(choice("back","punish:"+report.id()+":"+parts[3]))).at("duration"));
                }
                case "decide" -> {
                    if(parts.length!=5 || !Set.of("BAN","MUTE","WARN","SKIP").contains(parts[3])) { reply.accept(view("invalid")); return; }
                    long duration=parts[3].equals("SKIP")?0:parseDuration(parts[4],config.maxDurationSeconds);
                    if(parts[3].equals("SKIP")) decide(type,user,report,parts[3],duration,reply);
                    else reasonPrompt(type,user,report,parts[3],duration,reply);
                }
                default -> reply.accept(view("stale"));
            }
        });
    }

    
    public void message(BindingType type, String user, String raw, List<Upload> uploads, Consumer<View> reply, Runnable unhandled) {
        execute(reply, () -> {
            if(type!=BindingType.DISCORD || !config.enabled) { unhandled.run(); return; }
            String value=raw==null?"":raw.trim();
            Input input=inputs.get(key(type,user));
            if(input!=null && input.expires()<System.currentTimeMillis()) { inputs.remove(key(type,user)); input=null; }
            if(value.startsWith("/")) {
                inputs.remove(key(type,user));
                if(value.equals("/cancel")) {
                    Report draft=draft(type,user);
                    if(draft!=null && isReporter(draft,type,user)) {
                        store.transaction(() -> {
                            store.update("DELETE FROM report_evidence WHERE report=?",draft.id());
                            store.update("UPDATE reports SET status='CANCELLED' WHERE id=?",draft.id());
                        });
                    }
                    reply.accept(view("cancelled"));
                } else unhandled.run();
                return;
            }
            if(input!=null) {
                Report report=store.find(input.report());
                if(report==null || !report.open()) { inputs.remove(key(type,user)); reply.accept(view("stale")); return; }
                requireAdmin(type,user);
                if(input.action().startsWith("reason:")) {
                    String[] context=input.action().split(":");
                    if(value.isBlank() || value.length()>config.maxReasonLength || hasControls(value) || !uploads.isEmpty()) { reply.accept(view("invalid")); return; }
                    prepareReason(type,user,report,context[1],Long.parseLong(context[2]),value,reply);
                } else {
                    long seconds=parseDuration(value,config.maxDurationSeconds);
                    reasonPrompt(type,user,report,input.action(),seconds,reply);
                }
                return;
            }
            unhandled.run();
        });
    }

    private void start(BindingType type,String user,Consumer<View> reply) throws Exception {
        UUID account=accounts.getPlayerByBinding(type,user);
        if(account==null) throw new SecurityException();
        String name=accounts.getPlayerName(account);
        if(name==null || !name.matches("[A-Za-z0-9_]{3,16}")) throw new SecurityException();
        Report draft=draft(type,user);
        if(draft!=null) {
            if (!draft.account().equals(account)) {
                store.update("UPDATE reports SET account=?, reporter=? WHERE id=? AND status='DRAFT'",
                        account.toString(), name, draft.id());
            }
            return;
        }
        if(store.scalar("SELECT count(*) FROM reports WHERE platform=? AND reporter_id=? AND status IN ('OPEN','DRAFT','DECIDING','CREATING')",type.name(),user)>=config.maxOpenPerReporter) { reply.accept(view("limit")); return; }
        store.update("INSERT INTO reports(platform,reporter_id,account,reporter,created) VALUES(?,?,?,?,?)",type.name(),user,account.toString(),name,System.currentTimeMillis());

    }

    private Report draft(BindingType type,String user) throws Exception {
        return store.query("SELECT * FROM reports WHERE platform=? AND reporter_id=? AND status='DRAFT' ORDER BY id LIMIT 1",type.name(),user).stream().findFirst().orElse(null);
    }

    private void list(BindingType type,String user,long page,Consumer<View> reply) throws Exception {
        if(page<0 || page>1_000_000) throw new IllegalArgumentException();
        int pageSize=Math.min(10,config.buttonsPerRow("list",BindingType.DISCORD)*5-3);
        List<Report> reports=store.query("SELECT * FROM reports WHERE platform='DISCORD' AND status IN ('ACCEPTED','REJECTED') ORDER BY closed_at DESC,id DESC LIMIT ? OFFSET ?",pageSize+1,page*pageSize);
        List<Choice> choices=new ArrayList<>();
        for(Report report:reports.stream().limit(pageSize).toList()) choices.add(new Choice(format("listItem",report,Map.of()),PREFIX+"view:"+report.id()));
        if(page>0) choices.add(choice("previous","list:"+(page-1)));
        if(reports.size()>pageSize) choices.add(choice("next","list:"+(page+1)));
        choices.add(choice("back","menu"));
        reply.accept(new View(reports.isEmpty()?text("archiveEmpty"):text("archivePage").replace("{page}",String.valueOf(page+1)),choices).at("list"));
    }

    public View details(Report report) throws Exception {
        List<Choice> choices=new ArrayList<>();
        if(report.open()) {
            choices.add(choice("accept","accept:"+report.id()));
            choices.add(choice("reject","reject:"+report.id()));
        }
        choices.add(choice("list","list:0"));
        return new View(format(report.closed()?"archiveDetails":"details",report,Map.of()),choices,store.evidence(report.id())).at("details");
    }

    private void prepareReason(BindingType type,String user,Report report,String action,long seconds,String reason,Consumer<View> reply) throws Exception {
        pending.put(key(type,user),new Pending(report.id(),action,seconds,reason));
        inputs.remove(key(type,user));
        reply.accept(new View(format("confirmPunishment",report,Map.of("reason",reason,"decision",text(action.toLowerCase(Locale.ROOT)),"duration",seconds+"s")),List.of(choice("confirm","confirm:"+report.id()),choice("back","decide:"+report.id()+":"+action+":"+seconds+"s"))).at("confirmation"));
    }

    private void reasonPrompt(BindingType type,String user,Report report,String action,long seconds,Consumer<View> reply) throws Exception {
        inputs.put(key(type,user),new Input(report.id(),"reason:"+action+":"+seconds,System.currentTimeMillis()+300_000));
        reply.accept(new View(format("reasonPrompt",report,Map.of()),List.of(choice("writeReason","reason-entry:"+report.id()+":"+action+":"+seconds),choice("back","punish:"+report.id()+":"+action))).at("reason"));
    }

    public void customDuration(BindingType type,String user,long id,String action,String duration,Consumer<View> reply) {
        execute(reply,()-> {
            requireAdmin(type,user);
            if(!config.enabled || !Set.of("BAN","MUTE","WARN").contains(action)) throw new IllegalArgumentException();
            Report report=store.find(id);
            if(report==null || !report.open()) { reply.accept(view("stale")); return; }
            reasonPrompt(type,user,report,action,parseDuration(duration,config.maxDurationSeconds),reply);
        });
    }

    public void submitReason(BindingType type,String user,long id,String action,long seconds,String reason,Consumer<View> reply) {
        execute(reply,()-> {
            requireAdmin(type,user);
            if(!config.enabled || !Set.of("BAN","MUTE","WARN").contains(action)) throw new IllegalArgumentException();
            Report report=store.find(id);
            if(report==null || !report.open()) { reply.accept(view("stale")); return; }
            String value=reason.trim();
            if(value.isBlank() || value.length()>config.maxReasonLength || hasControls(value)) throw new IllegalArgumentException();
            prepareReason(type,user,report,action,seconds,value,reply);
        });
    }

    private void decide(BindingType type,String user,Report report,String decision,long seconds,Consumer<View> reply) throws Exception {
        decide(type,user,report,decision,seconds,"",null,reply);
    }

    private void decide(BindingType type, String user, Report report, String decision, long seconds, String reason,
                        String moderatorName, Consumer<View> reply) throws Exception {
        requireAdmin(type,user);
        if(!report.open() || report.platform()!=BindingType.DISCORD) { reply.accept(view("stale")); return; }
        boolean punish=Set.of("BAN","MUTE","WARN").contains(decision);
        if(punish && (seconds<1 || seconds>config.maxDurationSeconds)) throw new IllegalArgumentException();
        if(store.update("UPDATE reports SET status='DECIDING',decision=?,duration=?,moderator=?,reason=? WHERE id=? AND status='OPEN'",decision,seconds,type.name()+":"+user,reason,report.id())!=1) { reply.accept(view("stale")); return; }
        Report intent=store.find(report.id());
        if(punish) {
            FlectoneReportsHook.Result applied;
            try {
                
                applied = plugin.getServer().getScheduler().callSyncMethod(plugin,
                        () -> hook.punish(intent, intent.reason().replace("<", "\\<"), moderatorName)).get(30, TimeUnit.SECONDS);
            } catch(Exception e) {
                store.update("UPDATE reports SET status='OPEN' WHERE id=? AND status='DECIDING'", report.id());
                plugin.getLogger().warning("Report #"+report.id()+" punishment outcome uncertain: "+e.getClass().getSimpleName() + ": " + e.getMessage());
                reply.accept(new View(format("uncertain",intent,Map.of()),List.of(choice("back","view:"+report.id()))).at("error")); return;
            }
            if(applied!=FlectoneReportsHook.Result.APPLIED) {
                store.update("UPDATE reports SET status='OPEN' WHERE id=? AND status='DECIDING'",report.id());
                String failure=text("punishmentFailure."+applied.name());
                plugin.getLogger().warning("Report #"+report.id()+" punishment rejected: "+applied.name());
                reply.accept(new View(format("punishmentFailureDetails",intent,Map.of("failure",failure)),List.of(choice("back","view:"+report.id()))).at("error")); return;
            }
        }
        String status=decision.equals("REJECT")?"REJECTED":"ACCEPTED";
        store.transaction(() -> {
            store.update("UPDATE reports SET status=?,closed_at=? WHERE id=? AND status='DECIDING'",status,System.currentTimeMillis(),report.id());
            store.queue(report.platform(),report.reporterId(),report.id(),"result");
            if(!report.ticket().isEmpty()) store.queue(BindingType.DISCORD,report.ticket(),report.id(),"delete");
        });
        inputs.entrySet().removeIf(e -> e.getValue().report()==report.id());
        Report result=store.find(report.id());
        reply.accept(new View(format(status.equals("ACCEPTED")?"accepted":"rejected",result,Map.of()),List.of(choice("list","list:0"))).at("result"));
        flushQuietly();
    }

    private static boolean isReporter(Report report,BindingType type,String user) {
        return type==BindingType.DISCORD && report.platform()==type && report.reporterId().equals(user);
    }

    private void requireAdmin(BindingType type,String user) {
        if(!isAdmin(type,user)) throw new SecurityException();
    }

    private void requireOwner(Report report,BindingType type,String user) {
        if(!isReporter(report,type,user) || !report.account().equals(accounts.getPlayerByBinding(type,user))) throw new SecurityException();
    }

    private boolean notifying(BindingType type,String user) throws Exception {
        return admins.isNotifying(type,user);
    }
    private ReportTransport transport(BindingType type) {
        ReportTransport transport=transports.get(type);
        if(transport==null) throw new IllegalStateException("Transport offline");
        return transport;
    }

    private void flushQuietly() {
        if(stopped) return;
        try {
            store.discardLegacyDeliveries();
            if(!config.enabled) return;
            for(var delivery:store.deliveries()) {
                try {
                    Report report=store.find(delivery.report());
                    if(report==null || report.platform()!=BindingType.DISCORD) { store.update("DELETE FROM report_delivery WHERE id=?",delivery.id()); continue; }
                    if(delivery.kind().equals("result") && !isReporter(report,delivery.platform(),delivery.user())
                            && report.moderator().equals(delivery.platform().name()+":"+delivery.user())) {
                        store.update("DELETE FROM report_delivery WHERE id=?",delivery.id()); continue;
                    }
                    if(delivery.kind().equals("new") && (!report.open() || !admins.isAdmin(delivery.platform(),delivery.user()) || !notifying(delivery.platform(),delivery.user()))) {
                        store.update("DELETE FROM report_delivery WHERE id=?",delivery.id()); continue;
                    }
                    ReportTransport transport=transport(delivery.platform());
                    if(delivery.kind().equals("delete")) transport.deleteTicket(delivery.user());
                    else if(delivery.kind().equals("new")) transport.send(delivery.user(),new View(format("new",report,Map.of()),List.of(choice("list","view:"+report.id()))).at("details"));
                    else if(delivery.kind().equals("result")) transport.send(delivery.user(),new View(format(report.status().equals("ACCEPTED")?"accepted":"rejected",report,Map.of()),List.of()).at("result"));
                    store.update("DELETE FROM report_delivery WHERE id=?",delivery.id());
                } catch(Exception e) {
                    handleDeliveryFailure(delivery, e);
                }
            }
        } catch(Exception e) { plugin.getLogger().warning("Report delivery queue unavailable: "+e.getClass().getSimpleName()); }
    }

    private void handleDeliveryFailure(ReportStore.Delivery delivery, Exception error) {
        try {
            if (isPermanentDiscordError(error)) {
                store.update("DELETE FROM report_delivery WHERE id=?", delivery.id());
                plugin.getLogger().fine("Dropped permanently undeliverable report notification #" + delivery.id()
                        + " (" + delivery.kind() + "): " + error.getMessage());
                return;
            }
            int nextAttempts = delivery.attempts() + 1;
            if (nextAttempts >= 10) {
                store.update("DELETE FROM report_delivery WHERE id=?", delivery.id());
                plugin.getLogger().warning("Dropped report delivery #" + delivery.id()
                        + " (" + delivery.kind() + ") after " + nextAttempts + " failed attempts: " + error.getMessage());
                return;
            }
            long backoffMs = 30_000L * (1L << Math.min(nextAttempts - 1, 6));
            store.recordDeliveryFailure(delivery.id(), nextAttempts, System.currentTimeMillis() + backoffMs);
        } catch (Exception ignored) {
        }
    }

    private static boolean isPermanentDiscordError(Throwable error) {
        Throwable cur = error;
        while (cur != null) {
            if (cur instanceof net.dv8tion.jda.api.exceptions.ErrorResponseException ere) {
                int code = ere.getErrorCode();
                if (code == 50007 || code == 10003 || code == 10007 || code == 10013 || code == 50013) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    public String format(String key,Report report,Map<String,String> extra) throws Exception {
        Map<String,String> values=new HashMap<>(extra);
        if(report!=null) {
            values.put("id",String.valueOf(report.id())); values.put("reporter",report.reporter()); values.put("player",report.reporter());
            values.put("closedAt",report.closedAt()>0?java.time.format.DateTimeFormatter.ofPattern("HH:mm dd.MM.yyyy").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(report.closedAt())):text("archiveUnknownDate"));
            values.put("archiveDecision",report.status().equals("REJECTED")?text("archiveRejected"):report.decision().isBlank()?text("archiveAccepted"):text(report.decision().toLowerCase(Locale.ROOT)));
            values.put("archiveReason",report.reason().isBlank()?text("archiveNoReason"):report.reason());
            values.put("time",report.incidentTime().isBlank()?text("incidentTimeUnknown"):report.incidentTime());
            values.put("reason",report.reason()); values.put("offender",report.offender()); values.put("description",report.description());
            values.put("status",text("status."+report.status()));
            values.put("decision",report.decision().isEmpty()?"—":text(report.decision().toLowerCase(Locale.ROOT)));
            values.put("duration",report.duration()==0?"—":report.duration()+"s");
            values.put("count",String.valueOf(store.scalar("SELECT count(*) FROM report_evidence WHERE report=?",report.id())));
        }
        values.putAll(extra);
        Matcher matcher=Pattern.compile("\\{([A-Za-z]+)}").matcher(text(key));
        StringBuilder result=new StringBuilder();
        while(matcher.find()) matcher.appendReplacement(result,Matcher.quoteReplacement(values.getOrDefault(matcher.group(1),matcher.group())));
        matcher.appendTail(result);
        String formatted=result.toString();
        if(report!=null && Set.of("ticketInitial","details").contains(key) && !text(key).contains("{time}"))
            formatted+="\n"+format("incidentTimeLine",report,extra);
        return formatted;
    }

    private View view(String key) { return new View(text(key),List.of()).at("error"); }
    private String key(BindingType type,String user) { return type.name()+":"+user; }
    private static long number(String value) { return Long.parseLong(value); }
    public static long parseDuration(String value,long maximum) {
        if(!value.matches("[1-9][0-9]{0,8}[smhd]")) throw new IllegalArgumentException("Invalid duration");
        long multiplier=switch(value.charAt(value.length()-1)) { case 's' -> 1; case 'm' -> 60; case 'h' -> 3600; default -> 86400; };
        long seconds=Math.multiplyExact(Long.parseLong(value.substring(0,value.length()-1)),multiplier);
        if(seconds>maximum) throw new IllegalArgumentException("Duration exceeds limit");
        return seconds;
    }
    private static boolean hasControls(String value) { return value.chars().anyMatch(c -> Character.isISOControl(c) && c!='\n' && c!='\t'); }
    public static String safeFilename(String raw) {
        String name=raw==null?"evidence.bin":raw.replaceAll("[^A-Za-z0-9._-]","_");
        if(name.isBlank() || name.equals(".") || name.equals("..")) name="evidence.bin";
        return name.substring(0,Math.min(100,name.length()));
    }
    @FunctionalInterface private interface Work { void run() throws Exception; }
    private void execute(Consumer<View> reply,Work task) {
        if(stopped) return;
        worker.execute(() -> {
            try { task.run(); }
            catch(SecurityException e) { reply.accept(view("denied")); }
            catch(IllegalArgumentException e) { reply.accept(view("invalid")); }
            catch(Exception e) { plugin.getLogger().warning("Reports operation failed: "+e.getClass().getSimpleName()); reply.accept(view("error")); }
            finally { refreshClosedCount(); }
        });
    }
    @Override public void close() {
        stopped=true;
        worker.shutdown();
        
        Thread closer=new Thread(() -> {
            try { if(!worker.awaitTermination(40,TimeUnit.SECONDS)) worker.shutdownNow(); store.close(); }
            catch(Exception e) { plugin.getLogger().warning("Reports shutdown: "+e.getClass().getSimpleName()); }
        },"CaAuth-reports-close");
        closer.setDaemon(true); closer.start();
    }
}
