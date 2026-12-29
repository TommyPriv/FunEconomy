package net.funsmp.economy;

import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.*;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import net.milkbowl.vault.economy.AbstractEconomy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

public final class FunEconomy extends JavaPlugin implements CommandExecutor, TabCompleter {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private Connection connection;
    private Economy vault;
    private EconomyExpansion expansion;
    private final Map<UUID, BigDecimal> balanceCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> sentCache = new ConcurrentHashMap<>(), receivedCache = new ConcurrentHashMap<>();
    private final Map<String, UUID> nameCache = new ConcurrentHashMap<>();
    private final Map<Integer, List<Map.Entry<String,BigDecimal>>> baltopCache = new HashMap<>();
    private long baltopCacheAt = 0L;

    @Override public void onEnable() {
        saveDefaultConfig();
        try { openDatabase(); } catch (SQLException ex) { getLogger().severe("Could not open economy database: " + ex.getMessage()); getServer().getPluginManager().disablePlugin(this); return; }
        for (String command : List.of("money", "pay", "baltop", "eco")) {
            PluginCommand c = getCommand(command);
            if (c != null) { c.setExecutor(this); c.setTabCompleter(this); }
        }
        if (Bukkit.getPluginManager().getPlugin("Vault") != null) {
            vault = new VaultProvider();
            Bukkit.getServicesManager().register(Economy.class, vault, this, ServicePriority.Highest);
            getLogger().info("Vault economy provider registered.");
        }
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            expansion = new EconomyExpansion();
            expansion.register();
        }
        getLogger().info("FunEconomy enabled.");
    }

    @Override public void onDisable() {
        if (vault != null) Bukkit.getServicesManager().unregister(Economy.class, vault);
        if (expansion != null) expansion.unregister();
        try { if (connection != null && !connection.isClosed()) connection.close(); } catch (SQLException ex) { getLogger().warning(ex.getMessage()); }
    }

    private void openDatabase() throws SQLException {
        File folder = getDataFolder(); if (!folder.exists() && !folder.mkdirs()) throw new SQLException("Cannot create plugin folder");
        connection = DriverManager.getConnection("jdbc:sqlite:" + new File(folder, getConfig().getString("database.file", "economy.db")).getAbsolutePath());
        try (Statement s = connection.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA foreign_keys=ON");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA synchronous=NORMAL");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS accounts (uuid TEXT PRIMARY KEY, name TEXT NOT NULL, balance TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, payments_sent INTEGER NOT NULL DEFAULT 0, payments_received INTEGER NOT NULL DEFAULT 0)");
            s.executeUpdate("CREATE TABLE IF NOT EXISTS transactions (id INTEGER PRIMARY KEY AUTOINCREMENT, sender TEXT, recipient TEXT, amount TEXT NOT NULL, type TEXT NOT NULL, created_at INTEGER NOT NULL)");
            s.executeUpdate("CREATE INDEX IF NOT EXISTS idx_accounts_name ON accounts(name COLLATE NOCASE)");
            s.executeUpdate("CREATE INDEX IF NOT EXISTS idx_transactions_sender ON transactions(sender, created_at)");
            s.executeUpdate("CREATE INDEX IF NOT EXISTS idx_transactions_recipient ON transactions(recipient, created_at)");
        }
    }

    private BigDecimal configAmount(String path, String fallback) {
        try { return new BigDecimal(getConfig().getString(path, fallback)).max(BigDecimal.ZERO).setScale(scale(), RoundingMode.DOWN); }
        catch (NumberFormatException ex) { getLogger().warning("Invalid number in config: " + path + "; using " + fallback); return new BigDecimal(fallback).setScale(scale(), RoundingMode.DOWN); }
    }
    private BigDecimal maxBalance() { return configAmount("settings.max-balance", "1000000000"); }
    private BigDecimal startingBalance() { return configAmount("settings.starting-balance", "500").min(maxBalance()); }
    private int scale() { return Math.max(0, Math.min(8, getConfig().getInt("settings.decimal-places", 0))); }
    private BigDecimal amount(String input) {
        try { BigDecimal n = new BigDecimal(input).setScale(scale(), RoundingMode.UNNECESSARY); return n; }
        catch (RuntimeException ex) { return null; }
    }
    private synchronized void ensureAccount(OfflinePlayer p) throws SQLException {
        if (p.getUniqueId() == null) throw new SQLException("Player UUID unavailable");
        String name = Optional.ofNullable(p.getName()).orElse(p.getUniqueId().toString());
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = connection.prepareStatement("INSERT OR IGNORE INTO accounts(uuid,name,balance,created_at,updated_at) VALUES(?,?,?,?,?)")) {
            ps.setString(1,p.getUniqueId().toString()); ps.setString(2,name);
            ps.setString(3,startingBalance().toPlainString());
            ps.setLong(4,now); ps.setLong(5,now); ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement("UPDATE accounts SET name=? WHERE uuid=? AND name<>? COLLATE NOCASE")) { ps.setString(1,name); ps.setString(2,p.getUniqueId().toString()); ps.setString(3,name); ps.executeUpdate(); }
        nameCache.put(name.toLowerCase(Locale.ROOT),p.getUniqueId());
    }
    private synchronized BigDecimal balance(OfflinePlayer p) throws SQLException {
        ensureAccount(p);
        BigDecimal cached=balanceCache.get(p.getUniqueId()); if(cached!=null) return cached;
        try(PreparedStatement ps=connection.prepareStatement("SELECT balance FROM accounts WHERE uuid=?")) {
            ps.setString(1,p.getUniqueId().toString()); try(ResultSet rs=ps.executeQuery()) { if(!rs.next()) return BigDecimal.ZERO; BigDecimal b=new BigDecimal(rs.getString(1)); balanceCache.put(p.getUniqueId(),b); return b; }
        }
    }
    private synchronized void update(OfflinePlayer p, BigDecimal next, String type) throws SQLException {
        ensureAccount(p);
        if(next.signum()<0 || next.compareTo(maxBalance())>0) throw new SQLException("Balance out of range");
        BigDecimal previous=balance(p), change=next.subtract(previous);
        connection.setAutoCommit(false);
        try(PreparedStatement ps=connection.prepareStatement("UPDATE accounts SET balance=?,updated_at=? WHERE uuid=?");
            PreparedStatement tx=connection.prepareStatement("INSERT INTO transactions(sender,recipient,amount,type,created_at) VALUES(?,?,?,?,?)")) {
            ps.setString(1,next.toPlainString()); ps.setLong(2,System.currentTimeMillis()); ps.setString(3,p.getUniqueId().toString()); ps.executeUpdate();
            String uuid=p.getUniqueId().toString();
            tx.setString(1,change.signum()<0?uuid:null); tx.setString(2,change.signum()>0?uuid:null);
            tx.setString(3,change.abs().toPlainString()); tx.setString(4,type); tx.setLong(5,System.currentTimeMillis()); tx.executeUpdate();
            connection.commit(); balanceCache.put(p.getUniqueId(),next); baltopCache.clear();
        } catch(SQLException ex) { connection.rollback(); throw ex; } finally { connection.setAutoCommit(true); }
    }
    private synchronized boolean transfer(OfflinePlayer from, OfflinePlayer to, BigDecimal value) throws SQLException {
        if(from.getUniqueId().equals(to.getUniqueId()) || value.signum()<=0) return false;
        ensureAccount(from); ensureAccount(to);
        BigDecimal a=balance(from), b=balance(to);
        if(a.compareTo(value)<0 || b.add(value).compareTo(maxBalance())>0) return false;
        connection.setAutoCommit(false);
        try {
            try(PreparedStatement ps=connection.prepareStatement("UPDATE accounts SET balance=?,updated_at=?,payments_sent=payments_sent+1 WHERE uuid=?")) { ps.setString(1,a.subtract(value).toPlainString()); ps.setLong(2,System.currentTimeMillis()); ps.setString(3,from.getUniqueId().toString()); ps.executeUpdate(); }
            try(PreparedStatement ps=connection.prepareStatement("UPDATE accounts SET balance=?,updated_at=?,payments_received=payments_received+1 WHERE uuid=?")) { ps.setString(1,b.add(value).toPlainString()); ps.setLong(2,System.currentTimeMillis()); ps.setString(3,to.getUniqueId().toString()); ps.executeUpdate(); }
            try(PreparedStatement ps=connection.prepareStatement("INSERT INTO transactions(sender,recipient,amount,type,created_at) VALUES(?,?,?,'PAY',?)")) { ps.setString(1,from.getUniqueId().toString()); ps.setString(2,to.getUniqueId().toString()); ps.setString(3,value.toPlainString()); ps.setLong(4,System.currentTimeMillis()); ps.executeUpdate(); }
            connection.commit(); baltopCache.clear(); balanceCache.put(from.getUniqueId(),a.subtract(value)); balanceCache.put(to.getUniqueId(),b.add(value)); sentCache.remove(from.getUniqueId()); receivedCache.remove(to.getUniqueId()); return true;
        } catch(SQLException ex) { connection.rollback(); throw ex; } finally { connection.setAutoCommit(true); }
    }
    private synchronized long paymentCount(OfflinePlayer p, boolean sent) throws SQLException {
        Map<UUID,Long> cache=sent?sentCache:receivedCache; Long value=cache.get(p.getUniqueId()); if(value!=null)return value;
        ensureAccount(p); try(PreparedStatement ps=connection.prepareStatement("SELECT payments_"+(sent?"sent":"received")+" FROM accounts WHERE uuid=?")) { ps.setString(1,p.getUniqueId().toString()); try(ResultSet rs=ps.executeQuery()){long n=rs.next()?rs.getLong(1):0;cache.put(p.getUniqueId(),n);return n;} }
    }
    private synchronized List<Map.Entry<String,BigDecimal>> top(int page) throws SQLException {
        long now=System.currentTimeMillis();
        if(now-baltopCacheAt>30_000L){baltopCache.clear();baltopCacheAt=now;}
        List<Map.Entry<String,BigDecimal>> cached=baltopCache.get(page); if(cached!=null)return cached;
        List<Map.Entry<String,BigDecimal>> out=new ArrayList<>(); int limit=Math.max(1,getConfig().getInt("baltop.entries-per-page",10));
        try(PreparedStatement ps=connection.prepareStatement("SELECT name,balance FROM accounts ORDER BY CAST(balance AS REAL) DESC LIMIT ? OFFSET ?")) { ps.setInt(1,limit);ps.setInt(2,(page-1)*limit);try(ResultSet rs=ps.executeQuery()){while(rs.next())out.add(Map.entry(rs.getString(1),new BigDecimal(rs.getString(2))));} }
        List<Map.Entry<String,BigDecimal>> result=List.copyOf(out); baltopCache.put(page,result); return result;
    }
    private String format(BigDecimal n, boolean suffix) {
        String compactSuffix="";
        if(getConfig().getBoolean("formatting.compact-numbers",false)){
            BigDecimal abs=n.abs(), divisor=null;
            if(abs.compareTo(new BigDecimal("1000000000"))>=0){divisor=new BigDecimal("1000000000");compactSuffix="B";}
            else if(abs.compareTo(new BigDecimal("1000000"))>=0){divisor=new BigDecimal("1000000");compactSuffix="M";}
            else if(abs.compareTo(new BigDecimal("1000"))>=0){divisor=new BigDecimal("1000");compactSuffix="K";}
            if(divisor!=null)n=n.divide(divisor,1,RoundingMode.DOWN);
        }
        DecimalFormatSymbols symbols=new DecimalFormatSymbols(Locale.forLanguageTag(getConfig().getString("formatting.locale","de-DE").replace('_','-')));
        symbols.setGroupingSeparator(getConfig().getString("formatting.grouping-separator",".").charAt(0)); symbols.setDecimalSeparator(getConfig().getString("formatting.decimal-separator",",").charAt(0));
        int configured=Math.max(0,Math.min(8,getConfig().getInt("formatting.decimal-places",scale())));
        int digits=compactSuffix.isEmpty()?configured:Math.max(1,configured);
        DecimalFormat df=new DecimalFormat("#,##0"+(digits>0?"."+"0".repeat(digits):""),symbols); df.setRoundingMode(RoundingMode.DOWN);
        return df.format(n)+compactSuffix+(suffix?getConfig().getString("formatting.currency-suffix"," Coins"):"");
    }
    private String message(String key, Map<String,String> values) {
        String prefix=getConfig().getString("messages.prefix","<white>Fun</white><aqua>SMP</aqua> <dark_gray>»</dark_gray>");
        String body=getConfig().getString("messages."+key,"<white>"+key+"</white>");
        for(var e:values.entrySet()) body=body.replace("{"+e.getKey()+"}",MM.escapeTags(e.getValue()));
        return prefix+" <white>"+body+"</white>";
    }
    private void send(CommandSender sender,String key,Map<String,String> values) { sender.sendMessage(MM.deserialize(message(key,values))); }
    private Map<String,String> vars(String k,String v) { return Map.of(k,v); }
    private synchronized OfflinePlayer find(String name) {
        Player online=Bukkit.getPlayerExact(name); if(online!=null)return online;
        UUID cached=nameCache.get(name.toLowerCase(Locale.ROOT)); if(cached!=null)return Bukkit.getOfflinePlayer(cached);
        OfflinePlayer p=Bukkit.getOfflinePlayerIfCached(name); if(p!=null)return p;
        try(PreparedStatement ps=connection.prepareStatement("SELECT uuid,name FROM accounts WHERE name=? COLLATE NOCASE")) {
            ps.setString(1,name);
            try(ResultSet rs=ps.executeQuery()) {
                if(rs.next()) { UUID id=UUID.fromString(rs.getString(1)); nameCache.put(name.toLowerCase(Locale.ROOT),id); return Bukkit.getOfflinePlayer(id); }
            }
        } catch(SQLException ignored) {}
        return null;
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        try {
            switch(command.getName().toLowerCase(Locale.ROOT)) {
                case "money" -> {
                    if(args.length==0) { if(!(sender instanceof Player p)){send(sender,"player-only",Map.of());return true;} send(sender,"balance",vars("amount",format(balance(p),true))); }
                    else { if(!sender.hasPermission("funeconomy.money.others")){send(sender,"no-permission",Map.of());return true;} OfflinePlayer p=find(args[0]); if(p==null){send(sender,"player-not-found",Map.of());return true;} send(sender,"other-balance",Map.of("player",Optional.ofNullable(p.getName()).orElse(args[0]),"amount",format(balance(p),true))); }
                }
                case "pay" -> {
                    if(!getConfig().getBoolean("pay.enabled",true)){send(sender,"payment-disabled",Map.of());return true;}
                    if(!(sender instanceof Player p)){send(sender,"player-only",Map.of());return true;}
                    if(args.length!=2){send(sender,"pay-usage",Map.of());return true;}
                    OfflinePlayer target=find(args[0]); BigDecimal n=amount(args[1]);
                    if(target==null){send(sender,"player-not-found",Map.of());return true;} if(target.getUniqueId().equals(p.getUniqueId())){send(sender,"payment-self",Map.of());return true;}
                    if(n==null || n.compareTo(configAmount("pay.minimum-amount", "1"))<0 || n.compareTo(configAmount("pay.maximum-amount", "100000000"))>0){send(sender,"invalid-amount",Map.of());return true;}
                    if(!transfer(p,target,n)){send(sender,"insufficient-funds",Map.of());return true;}
                    send(sender,"payment-success",Map.of("amount",format(n,false),"player",Optional.ofNullable(target.getName()).orElse(args[0])));
                    if(target.isOnline()) send(target.getPlayer(),"payment-received",Map.of("amount",format(n,false),"player",p.getName()));
                }
                case "baltop" -> {
                    if(!getConfig().getBoolean("baltop.enabled",true)){send(sender,"baltop-empty",Map.of());return true;}
                    int page=1; if(args.length>0)try{page=Math.max(1,Integer.parseInt(args[0]));}catch(NumberFormatException ignored){}
                    int pageSize=Math.max(1,getConfig().getInt("baltop.entries-per-page",10));
                    page=Math.min(page, Integer.MAX_VALUE/pageSize);
                    send(sender,"baltop-title",vars("page",String.valueOf(page))); List<Map.Entry<String,BigDecimal>> rows=top(page); int start=(page-1)*pageSize;
                    if(rows.isEmpty())send(sender,"baltop-empty",Map.of());
                    for(int i=0;i<rows.size();i++)send(sender,"baltop-entry",Map.of("position",String.valueOf(start+i+1),"player",rows.get(i).getKey(),"amount",format(rows.get(i).getValue(),true)));
                }
                case "eco" -> {
                    if(args.length==0){send(sender,"eco-help",Map.of());return true;}
                    if(args[0].equalsIgnoreCase("reload")){if(!sender.hasPermission("funeconomy.admin.reload")){send(sender,"no-permission",Map.of());return true;}reloadConfig();send(sender,"reload-success",Map.of());return true;}
                    if(args.length<2){send(sender,"eco-help",Map.of());return true;}
                    OfflinePlayer target=find(args[1]); if(target==null){send(sender,"player-not-found",Map.of());return true;}
                    String action=args[0].toLowerCase(Locale.ROOT); String perm="funeconomy.admin."+action;
                    if(!sender.hasPermission(perm)){send(sender,"no-permission",Map.of());return true;}
                    if(action.equals("reset")){update(target,startingBalance(),"RESET");send(sender,"reset-success",Map.of());return true;}
                    if(args.length<3){send(sender,"eco-help",Map.of());return true;} BigDecimal n=amount(args[2]); if(n==null||n.signum()<0){send(sender,"invalid-amount",Map.of());return true;}
                    BigDecimal old=balance(target), next=switch(action){case "give"->old.add(n);case "take"->old.subtract(n);case "set"->n;default->null;};
                    if(next==null||next.signum()<0||next.compareTo(maxBalance())>0){send(sender,"invalid-amount",Map.of());return true;}
                    update(target,next,action.toUpperCase(Locale.ROOT));send(sender,"admin-success",vars("amount",format(next,true)));
                }
            }
        } catch(SQLException ex){getLogger().severe("Economy operation failed: "+ex.getMessage()); send(sender,"database-error",Map.of());}
        return true;
    }
    @Override public List<String> onTabComplete(CommandSender s,Command c,String a,String[] args) {
        if(c.getName().equalsIgnoreCase("eco")&&args.length==1)return List.of("give","take","set","reset","reload").stream().filter(x->x.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        return List.of();
    }
    private final class VaultProvider extends AbstractEconomy {
        @Override public boolean isEnabled(){return FunEconomy.this.isEnabled();}
        @Override public String getName(){return "FunEconomy";}
        @Override public int fractionalDigits(){return scale();}
        @Override public String format(double amount){return FunEconomy.this.format(BigDecimal.valueOf(amount),true);}
        @Override public String currencyNamePlural(){return getConfig().getString("settings.currency-name","Coins");}
        @Override public String currencyNameSingular(){return currencyNamePlural();}
        @Override public boolean hasBankSupport(){return false;}
        @Override public boolean hasAccount(String name,String world){return hasAccount(name);}
        @Override public double getBalance(String name,String world){return getBalance(name);}
        @Override public boolean has(String name,String world,double amount){return has(name,amount);}
        @Override public boolean has(OfflinePlayer p,String world,double amount){return has(p,amount);}
        @Override public EconomyResponse withdrawPlayer(String name,String world,double amount){return withdrawPlayer(name,amount);}
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer p,String world,double amount){return withdrawPlayer(p,amount);}
        @Override public EconomyResponse depositPlayer(String name,String world,double amount){return depositPlayer(name,amount);}
        @Override public EconomyResponse depositPlayer(OfflinePlayer p,String world,double amount){return depositPlayer(p,amount);}
        @Override public boolean createPlayerAccount(String name,String world){return createPlayerAccount(name);}
        @Override public boolean createPlayerAccount(OfflinePlayer p,String world){return createPlayerAccount(p);}
        @Override public EconomyResponse createBank(String name,String player){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse createBank(String name,OfflinePlayer player){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse deleteBank(String name){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse bankBalance(String name){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse bankHas(String name,double amount){return fail(amount,"Bank accounts are not supported");}
        @Override public EconomyResponse bankWithdraw(String name,double amount){return fail(amount,"Bank accounts are not supported");}
        @Override public EconomyResponse bankDeposit(String name,double amount){return fail(amount,"Bank accounts are not supported");}
        @Override public EconomyResponse isBankOwner(String name,String player){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse isBankOwner(String name,OfflinePlayer player){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse isBankMember(String name,String player){return fail(0,"Bank accounts are not supported");}
        @Override public EconomyResponse isBankMember(String name,OfflinePlayer player){return fail(0,"Bank accounts are not supported");}
        @Override public List<String> getBanks(){return List.of();}
        @Override public boolean hasAccount(OfflinePlayer p){try{ensureAccount(p);return true;}catch(SQLException e){return false;}}
        @Override public boolean hasAccount(String name){OfflinePlayer p=find(name);return p!=null&&hasAccount(p);}
        @Override public double getBalance(OfflinePlayer p){try{return balance(p).doubleValue();}catch(SQLException e){return 0;}}
        @Override public double getBalance(String name){OfflinePlayer p=find(name);return p==null?0:getBalance(p);}
        @Override public boolean has(OfflinePlayer p,double amount){return amount>=0&&getBalance(p)>=amount;}
        @Override public boolean has(String name,double amount){OfflinePlayer p=find(name);return p!=null&&has(p,amount);}
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer p,double amount){return change(p,amount,false);}
        @Override public EconomyResponse withdrawPlayer(String name,double amount){OfflinePlayer p=find(name);return p==null?fail(amount,"Unknown account"):withdrawPlayer(p,amount);}
        @Override public EconomyResponse depositPlayer(OfflinePlayer p,double amount){return change(p,amount,true);}
        @Override public EconomyResponse depositPlayer(String name,double amount){OfflinePlayer p=find(name);return p==null?fail(amount,"Unknown account"):depositPlayer(p,amount);}
        private EconomyResponse change(OfflinePlayer p,double value,boolean deposit){
            if(!Double.isFinite(value)||value<0)return fail(value,"Invalid amount");
            try{BigDecimal n=BigDecimal.valueOf(value).setScale(scale(),RoundingMode.HALF_UP), old=balance(p), next=deposit?old.add(n):old.subtract(n);
                if(next.signum()<0||next.compareTo(maxBalance())>0)return fail(value,"Balance limit exceeded");
                update(p,next,deposit?"VAULT_DEPOSIT":"VAULT_WITHDRAW");return new EconomyResponse(value,next.doubleValue(),ResponseType.SUCCESS,null);
            }catch(Exception e){return fail(value,e.getMessage());}
        }
        private EconomyResponse fail(double amount,String error){return new EconomyResponse(amount,0,ResponseType.FAILURE,error);}
        @Override public boolean createPlayerAccount(OfflinePlayer p){try{ensureAccount(p);return true;}catch(SQLException e){return false;}}
        @Override public boolean createPlayerAccount(String name){OfflinePlayer p=find(name);return p!=null&&createPlayerAccount(p);}
    }
    private synchronized int rank(OfflinePlayer player) throws SQLException {
        try(PreparedStatement ps=connection.prepareStatement("SELECT COUNT(*) + 1 FROM accounts WHERE CAST(balance AS REAL) > CAST((SELECT balance FROM accounts WHERE uuid=?) AS REAL)")) { ps.setString(1,player.getUniqueId().toString()); try(ResultSet rs=ps.executeQuery()){return rs.next()?rs.getInt(1):0;} }
    }
    private final class EconomyExpansion extends PlaceholderExpansion {
        @Override public String getIdentifier(){return "funeconomy";}
        @Override public String getAuthor(){return "TommyPriv";}
        @Override public String getVersion(){return getPluginMeta().getVersion();}
        @Override public boolean persist(){return true;}
        @Override public String onRequest(OfflinePlayer p,String params){
            try{
                if(params.equalsIgnoreCase("currency"))return getConfig().getString("settings.currency-name","Coins");
                if(params.equalsIgnoreCase("currency_symbol"))return getConfig().getString("settings.currency-symbol","Coins");
                if(p==null)return "";
                BigDecimal b=balance(p);
                return switch(params.toLowerCase(Locale.ROOT)){
                    case "balance"->format(b,true); case "balance_formatted"->format(b,true); case "balance_raw"->b.toPlainString();
                    case "payments_sent"->String.valueOf(paymentCount(p,true)); case "payments_received"->String.valueOf(paymentCount(p,false));
                    case "baltop_position"->String.valueOf(rank(p));
                    default->topPlaceholder(params);
                };
            }catch(SQLException e){return "";}
        }
        private String topPlaceholder(String key)throws SQLException{
            if(!key.matches("baltop_([1-9]|10)_(name|balance|balance_formatted)"))return null;
            String[] bits=key.split("_");int index=Integer.parseInt(bits[1])-1;int pageSize=Math.max(1,getConfig().getInt("baltop.entries-per-page",10));List<Map.Entry<String,BigDecimal>> list=top(index/pageSize+1);
            int rowIndex=index%pageSize;if(rowIndex>=list.size())return "";var row=list.get(rowIndex);
            return switch(key.substring(key.lastIndexOf("_")+1).equals("formatted")?"balance_formatted":bits[2]){case "name"->row.getKey();case "balance"->row.getValue().toPlainString();default->format(row.getValue(),true);};
        }
    }
}