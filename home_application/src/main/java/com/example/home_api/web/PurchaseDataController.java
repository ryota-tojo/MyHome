package com.example.home_api.web;

import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@Controller
public class PurchaseDataController {
    private final JdbcTemplate jdbc;
    public PurchaseDataController(JdbcTemplate jdbc){this.jdbc=jdbc;}

    @GetMapping("/shopping")
    String input(HttpSession session, Authentication auth, Model model) {
        String groupId = group(session);
        populateInputModel(groupId, auth.getName(), model, null);
        return "shopping";
    }

    @PostMapping("/shopping")
    @Transactional
    String create(@RequestParam MultiValueMap<String,String> params,
                  @RequestParam(defaultValue = "false") boolean ignoreSimilar,
                  HttpSession session, Authentication auth, Model model) {
        String groupId = group(session);
        LocalDate shoppingDate = date(params, "shoppingDate");
        positive(value(params, "amount"));
        if (isClosed(groupId, shoppingDate)) return "redirect:/shopping?error=closed";

        if (!ignoreSimilar) {
            List<Map<String,Object>> similarRows = similarPurchases(groupId, params);
            if (!similarRows.isEmpty()) {
                populateInputModel(groupId, auth.getName(), model, params);
                model.addAttribute("similarRows", similarRows);
                model.addAttribute("showSimilarDialog", true);
                return "shopping";
            }
        }

        insert(groupId, auth.getName(), params);
        return "redirect:/shopping?created";
    }

    @GetMapping("/shopping/templates") String templates(HttpSession s,Model m){String g=group(s);m.addAttribute("templates",jdbc.queryForList("SELECT p.*,(SELECT string_agg(c.category_name,'、' ORDER BY c.category_no) FROM category c WHERE c.id=ANY(string_to_array(COALESCE(p.category_ids,''),','))) category_names,(SELECT string_agg(pm.payment_name,'、' ORDER BY pm.payment_no) FROM payment_method pm WHERE pm.id=ANY(string_to_array(COALESCE(p.payment_method_ids,''),','))) payment_names,(SELECT string_agg(u.user_name,'、' ORDER BY gm.member_no,u.user_name) FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id WHERE gm.group_id=p.group_id AND u.user_id=ANY(string_to_array(COALESCE(p.member_ids,''),','))) member_names,(SELECT string_agg(sl.label_name,'、' ORDER BY sl.label_no) FROM shopping_label sl WHERE sl.id=ANY(string_to_array(COALESCE(p.label_ids,''),','))) label_names FROM purchase_pattern p WHERE p.group_id=? AND p.pattern_type='TEMPLATE' AND p.disabled_flag=0 AND p.auto_disabled=0 ORDER BY p.display_no",g));m.addAttribute("today",LocalDate.now());return "purchase-template-entry";}
    @PostMapping("/shopping/templates") @Transactional String templatesCreate(@RequestParam(required=false) List<String> templateIds,@RequestParam String shoppingDate,HttpSession s,Authentication a){String g=group(s);if(templateIds==null||templateIds.isEmpty())return "redirect:/shopping/templates?error=unselected";LocalDate d=parseDate(shoppingDate);if(isClosed(g,d))return "redirect:/shopping/templates?error=closed";List<Map<String,Object>> selected=new ArrayList<>();for(String id:templateIds.stream().distinct().toList()){var rows=jdbc.queryForList("SELECT * FROM purchase_pattern WHERE id=? AND group_id=? AND pattern_type='TEMPLATE' AND disabled_flag=0 AND auto_disabled=0",id,g);if(rows.isEmpty())return "redirect:/shopping/templates?error=missing";Map<String,Object>x=rows.get(0);if(x.get("amount")==null||first(x.get("category_ids"),null)==null||first(x.get("payment_method_ids"),null)==null)return "redirect:/shopping/templates?error=incomplete";selected.add(x);}for(Map<String,Object>x:selected)insertTemplate(g,a.getName(),d,x);return "redirect:/shopping/templates?created="+selected.size();}
    @PostMapping("/shopping/templates/{id}") @Transactional String template(@PathVariable String id,@RequestParam String shoppingDate,HttpSession s,Authentication a){String g=group(s);var rows=jdbc.queryForList("SELECT * FROM purchase_pattern WHERE id=? AND group_id=? AND pattern_type='TEMPLATE' AND disabled_flag=0 AND auto_disabled=0",id,g);if(rows.isEmpty())return "redirect:/shopping/templates?error=missing";LocalDate d=parseDate(shoppingDate);if(isClosed(g,d))return "redirect:/shopping/templates?error=closed";Map<String,Object>x=rows.get(0);if(x.get("amount")==null||first(x.get("category_ids"),null)==null||first(x.get("payment_method_ids"),null)==null)return "redirect:/shopping/templates?error=incomplete";jdbc.update("INSERT INTO shopping(group_id,shopping_date,shopping_user_id,category_id,type,payment,settlement,amount,shopping_label_id,remarks,create_user_id,fixed_flag,create_date,update_date,payment_method_id,shopping_label_ids) VALUES (?,?,?,?,?,?,?,?,?,?,?,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,?)",g,Timestamp.valueOf(d.atStartOfDay()),first(x.get("member_ids"),a.getName()),first(x.get("category_ids"),null),type(x.get("transaction_type")),0,settlement(x.get("settlement_status")),number(x.get("amount")),null,text(x.get("note")),a.getName(),first(x.get("payment_method_ids"),null),text(x.get("label_ids")));return "redirect:/shopping/templates?created";}

    @GetMapping("/group/purchases")
    String manage(@RequestParam MultiValueMap<String,String> params,HttpSession session,Model model){
        String groupId=group(session);
        MultiValueMap<String,String> filters=new LinkedMultiValueMap<>();
        for(String key:List.of("dateFrom","dateTo","createdFrom","createdTo","updatedFrom","updatedTo","settledFrom","settledTo","amountFrom","amountTo","categoryIds","type","paymentIds","memberIds","settlement","labelIds","remarks")){
            List<String> values=params.get(key);
            if(values!=null)filters.put(key,new ArrayList<>(values));
        }
        int requestedPage=parsePositiveInt(params.getFirst("page"),1);
        if(filters.isEmpty()){
            YearMonth current=YearMonth.now();
            filters.set("dateFrom",current.atDay(1).toString());
            filters.set("dateTo",current.atEndOfMonth().toString());
        }

        masters(groupId,model);
        model.addAttribute("patterns",patterns(groupId,"SEARCH"));
        model.addAttribute("filters",filters);

        List<Map<String,Object>> allRows=search(groupId,filters);
        allRows.forEach(row->row.put("reference_warning",invalidShopping(groupId,((Number)row.get("id")).longValue())?1:0));
        int pageSize=pageSize();
        int total=allRows.size();
        int pages=Math.max(1,(int)Math.ceil(total/(double)pageSize));
        int page=Math.min(requestedPage,pages);
        int from=Math.min((page-1)*pageSize,total);
        int to=Math.min(from+pageSize,total);

        model.addAttribute("rows",allRows.subList(from,to));
        model.addAttribute("summary",purchaseSummary(allRows));
        model.addAttribute("invalidReferenceCount",allRows.stream().filter(row->numberValue(row.get("reference_warning"))==1&&numberValue(row.get("monthly_closed"))!=1).count());
        model.addAttribute("page",page);
        model.addAttribute("pages",pages);
        model.addAttribute("total",total);
        model.addAttribute("previousPageUrl",page>1?purchasePageUrl(filters,page-1):null);
        model.addAttribute("nextPageUrl",page<pages?purchasePageUrl(filters,page+1):null);
        return "group/purchase-manage";
    }
    @PostMapping("/group/purchases/settle") @Transactional String settle(@RequestParam(required=false) List<Long> ids,HttpSession s){String g=group(s);if(ids!=null)for(Long id:ids)jdbc.update("UPDATE shopping SET settlement=2,update_date=CURRENT_TIMESTAMP WHERE id=? AND group_id=? AND fixed_flag=0 AND NOT EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=shopping.group_id AND f.year=EXTRACT(YEAR FROM shopping.shopping_date)::int AND f.month=EXTRACT(MONTH FROM shopping.shopping_date)::int)",id,g);return "redirect:/group/purchases?settled";}
    @PostMapping("/group/purchases/unsettle") @Transactional String unsettle(@RequestParam(required=false) List<Long> ids,HttpSession s){String g=group(s);if(ids!=null)for(Long id:ids)jdbc.update("UPDATE shopping SET settlement=1,update_date=CURRENT_TIMESTAMP WHERE id=? AND group_id=? AND fixed_flag=0 AND NOT EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=shopping.group_id AND f.year=EXTRACT(YEAR FROM shopping.shopping_date)::int AND f.month=EXTRACT(MONTH FROM shopping.shopping_date)::int)",id,g);return "redirect:/group/purchases?unsettled";}
    @PostMapping("/group/purchases/delete") @Transactional String bulkDelete(@RequestParam(required=false) List<Long> ids,HttpSession s){String g=group(s);if(ids!=null)for(Long id:ids)jdbc.update("DELETE FROM shopping s WHERE s.id=? AND s.group_id=? AND COALESCE(s.settlement,1)<>2 AND s.fixed_flag=0 AND NOT EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=s.group_id AND f.year=EXTRACT(YEAR FROM s.shopping_date)::int AND f.month=EXTRACT(MONTH FROM s.shopping_date)::int)",id,g);return "redirect:/group/purchases?deleted";}
    @GetMapping("/group/purchases/{id}") String edit(@PathVariable long id,HttpSession s,Model m){String g=group(s);var rows=jdbc.queryForList("SELECT s.*,CASE WHEN s.fixed_flag=1 OR EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=s.group_id AND f.year=EXTRACT(YEAR FROM s.shopping_date)::int AND f.month=EXTRACT(MONTH FROM s.shopping_date)::int) THEN 1 ELSE 0 END monthly_closed,"+invalidReferenceCase("s")+" reference_warning FROM shopping s WHERE s.id=? AND s.group_id=?",id,g);if(rows.isEmpty())return "redirect:/group/purchases";masters(g,m);m.addAttribute("row",rows.get(0));return "group/purchase-edit";}
    @PostMapping("/group/purchases/{id}") @Transactional String update(@PathVariable long id,@RequestParam MultiValueMap<String,String> p,HttpSession s){String g=group(s);if(closedRow(g,id))return "redirect:/group/purchases/"+id+"?error=closed";LocalDate d=date(p,"shoppingDate");if(isClosed(g,d))return "redirect:/group/purchases/"+id+"?error=closed";jdbc.update("UPDATE shopping SET shopping_date=?,category_id=?,type=?,payment_method_id=?,amount=?,shopping_user_id=?,settlement=?,shopping_label_ids=?,remarks=?,update_date=CURRENT_TIMESTAMP WHERE id=? AND group_id=? AND fixed_flag=0",Timestamp.valueOf(d.atStartOfDay()),value(p,"categoryId"),type(value(p,"type")),value(p,"paymentMethodId"),positive(value(p,"amount")),value(p,"memberId"),settlement(value(p,"settlement")),csv(p,"labelIds"),value(p,"remarks"),id,g);return "redirect:/group/purchases/"+id+"?updated";}
    @PostMapping("/group/purchases/{id}/delete") @Transactional String delete(@PathVariable long id,HttpSession s){String g=group(s);int deleted=jdbc.update("DELETE FROM shopping s WHERE s.id=? AND s.group_id=? AND COALESCE(s.settlement,1)<>2 AND s.fixed_flag=0 AND NOT EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=s.group_id AND f.year=EXTRACT(YEAR FROM s.shopping_date)::int AND f.month=EXTRACT(MONTH FROM s.shopping_date)::int)",id,g);return deleted>0?"redirect:/group/purchases?deleted":"redirect:/group/purchases/"+id+"?error=notDeletable";}

    @GetMapping("/group/monthly") String monthly(@RequestParam(required=false) Integer year,HttpSession s,Model m){String g=group(s);int y=year==null?LocalDate.now().getYear():year;m.addAttribute("year",y);m.addAttribute("months",monthStatus(g,y));return "group/monthly";}
    @GetMapping("/group/monthly/{year}/{month}") String monthlyDetail(@PathVariable int year,@PathVariable int month,HttpSession s,Model m){String g=group(s);YearMonth ym=YearMonth.of(year,month);boolean isClosed=closed(g,year,month);m.addAttribute("year",year);m.addAttribute("month",month);m.addAttribute("closed",isClosed);m.addAttribute("dateReady",!LocalDate.now().isBefore(ym.atEndOfMonth()));m.addAttribute("unsettled",count(g,"SELECT count(*) FROM shopping WHERE group_id=? AND EXTRACT(YEAR FROM shopping_date)=? AND EXTRACT(MONTH FROM shopping_date)=? AND COALESCE(settlement,1)<>2",year,month));m.addAttribute("budgetReady",budgetReady(g,year,month));int invalid=isClosed?0:invalidReferences(g,year,month);m.addAttribute("invalidReferences",invalid);m.addAttribute("referenceIssues",isClosed?List.of():referenceIssues(g,year,month));m.addAttribute("members",monthlyMembers(g,year,month));return "group/monthly-detail";}
    @PostMapping("/group/monthly/{year}/{month}/close") @Transactional String close(@PathVariable int year,@PathVariable int month,HttpSession s){String g=group(s);if(!canCloseMonth(g,year,month))return "redirect:/group/monthly/"+year+"/"+month+"?error=condition";closeMonth(g,year,month);return "redirect:/group/monthly/"+year+"/"+month+"?closed";}
    @PostMapping("/group/monthly/{year}/close-bulk") @Transactional String closeBulk(@PathVariable int year,@RequestParam(required=false) List<Integer> months,HttpSession session){String group=group(session);List<Integer> targets=months==null?List.of():months.stream().filter(Objects::nonNull).distinct().sorted().toList();if(targets.isEmpty())return "redirect:/group/monthly?year="+year+"&error=unselected";boolean invalid=targets.stream().anyMatch(month->month<1||month>12||closed(group,year,month)||!canCloseMonth(group,year,month));if(invalid)return "redirect:/group/monthly?year="+year+"&error=condition";targets.forEach(month->closeMonth(group,year,month));return "redirect:/group/monthly?year="+year+"&bulkClosed="+targets.size();}
    @PostMapping("/group/monthly/{year}/{month}/reopen") @Transactional String reopen(@PathVariable int year,@PathVariable int month,HttpSession s){String g=group(s);jdbc.update("DELETE FROM fixed WHERE group_id=? AND year=? AND month=?",g,year,month);jdbc.update("DELETE FROM monthly_master_snapshot WHERE group_id=? AND year=? AND month=?",g,year,month);jdbc.update("UPDATE shopping SET fixed_flag=0,update_date=CURRENT_TIMESTAMP WHERE group_id=? AND EXTRACT(YEAR FROM shopping_date)=? AND EXTRACT(MONTH FROM shopping_date)=?",g,year,month);jdbc.update("UPDATE budgets SET fixed_flag=0,update_date=CURRENT_TIMESTAMP WHERE group_id=? AND year=? AND month=?",g,year,month);return "redirect:/group/monthly/"+year+"/"+month+"?reopened&revalidate=true";}

    private void insert(String g,String user,MultiValueMap<String,String>p){jdbc.update("INSERT INTO shopping(group_id,shopping_date,shopping_user_id,category_id,type,payment,settlement,amount,shopping_label_id,remarks,create_user_id,fixed_flag,create_date,update_date,payment_method_id,shopping_label_ids) VALUES (?,?,?,?,?,0,?,?,NULL,?,?,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,?)",g,Timestamp.valueOf(date(p,"shoppingDate").atStartOfDay()),value(p,"memberId"),value(p,"categoryId"),type(value(p,"type")),settlement(value(p,"settlement")),positive(value(p,"amount")),value(p,"remarks"),user,value(p,"paymentMethodId"),csv(p,"labelIds"));}
    private void populateInputModel(String groupId,String currentUserId,Model model,MultiValueMap<String,String> params){
        masters(groupId,model);
        model.addAttribute("patterns",patterns(groupId,"INPUT"));
        model.addAttribute("currentUserId",currentUserId);
        model.addAttribute("inputShoppingDate",params==null?LocalDate.now().toString():value(params,"shoppingDate"));
        model.addAttribute("inputMemberId",params==null?currentUserId:value(params,"memberId"));
        model.addAttribute("inputCategoryId",params==null?"":value(params,"categoryId"));
        model.addAttribute("inputType",params==null?"EXPENSE":value(params,"type"));
        model.addAttribute("inputPaymentMethodId",params==null?"":value(params,"paymentMethodId"));
        model.addAttribute("inputAmount",params==null?1:positive(value(params,"amount")));
        model.addAttribute("inputSettlement",params==null?"UNSETTLED":value(params,"settlement"));
        model.addAttribute("inputLabelIds",params==null?List.of():Optional.ofNullable(params.get("labelIds")).orElse(List.of()));
        model.addAttribute("inputRemarks",params==null?"":value(params,"remarks"));
        model.addAttribute("recentPurchases",jdbc.queryForList("SELECT s.id,s.shopping_date,s.type,s.amount,s.settlement,s.fixed_flag,s.create_date,to_char(s.create_date,'YYYY/MM/DD HH24:MI:SS') create_date_display,c.category_name,pm.payment_name,u.user_name,COALESCE((SELECT string_agg(sl.label_name,'、' ORDER BY sl.label_no) FROM shopping_label sl WHERE sl.group_id=s.group_id AND sl.id=ANY(string_to_array(COALESCE(s.shopping_label_ids,''),','))),'') label_names,"+invalidReferenceCase("s")+" reference_warning FROM shopping s LEFT JOIN category c ON c.id=s.category_id LEFT JOIN payment_method pm ON pm.id=s.payment_method_id LEFT JOIN \"user\" u ON u.user_id=s.shopping_user_id WHERE s.group_id=? ORDER BY s.create_date DESC,s.id DESC LIMIT 10",groupId));
    }
    private List<Map<String,Object>> similarPurchases(String groupId,MultiValueMap<String,String> params){
        String sql="SELECT s.id,s.shopping_date,s.type,s.amount,s.create_date,u.user_name,c.category_name,pm.payment_name,"+
                "COALESCE((SELECT string_agg(sl.label_name,'、' ORDER BY sl.label_no) FROM shopping_label sl WHERE sl.group_id=s.group_id AND sl.id=ANY(string_to_array(COALESCE(s.shopping_label_ids,''),','))),'') label_names " +
                "FROM shopping s LEFT JOIN \"user\" u ON u.user_id=s.shopping_user_id LEFT JOIN category c ON c.id=s.category_id LEFT JOIN payment_method pm ON pm.id=s.payment_method_id " +
                "WHERE s.group_id=? AND s.shopping_date::date=? AND s.shopping_user_id=? AND s.category_id=? AND s.type=? AND s.amount=? " +
                "AND COALESCE((SELECT string_agg(label_id,',' ORDER BY label_id) FROM unnest(string_to_array(COALESCE(s.shopping_label_ids,''),',')) label_id WHERE label_id<>''),'')=? " +
                "ORDER BY s.create_date DESC,s.id DESC";
        return jdbc.queryForList(sql,groupId,java.sql.Date.valueOf(date(params,"shoppingDate")),value(params,"memberId"),value(params,"categoryId"),type(value(params,"type")),positive(value(params,"amount")),canonicalLabels(params));
    }
    private String canonicalLabels(MultiValueMap<String,String> params){
        List<String> labels=params.get("labelIds");
        if(labels==null)return "";
        return labels.stream().filter(Objects::nonNull).map(String::strip).filter(v->!v.isBlank()).distinct().sorted().collect(java.util.stream.Collectors.joining(","));
    }
    private void insertTemplate(String g,String user,LocalDate d,Map<String,Object>x){jdbc.update("INSERT INTO shopping(group_id,shopping_date,shopping_user_id,category_id,type,payment,settlement,amount,shopping_label_id,remarks,create_user_id,fixed_flag,create_date,update_date,payment_method_id,shopping_label_ids) VALUES (?,?,?,?,?,?,?,?,?,?,?,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,?)",g,Timestamp.valueOf(d.atStartOfDay()),first(x.get("member_ids"),user),first(x.get("category_ids"),null),type(x.get("transaction_type")),0,settlement(x.get("settlement_status")),number(x.get("amount")),null,text(x.get("note")),user,first(x.get("payment_method_ids"),null),text(x.get("label_ids")));}
    private void masters(String g,Model m){m.addAttribute("categories",jdbc.queryForList("SELECT id,category_name name FROM category WHERE group_id=? AND disabled_flag=0 ORDER BY category_no",g));m.addAttribute("payments",jdbc.queryForList("SELECT id,payment_name name FROM payment_method WHERE group_id=? AND disabled_flag=0 ORDER BY payment_no",g));m.addAttribute("labels",jdbc.queryForList("SELECT id,label_name name FROM shopping_label WHERE group_id=? AND disabled_flag=0 ORDER BY label_no",g));m.addAttribute("members",jdbc.queryForList("SELECT u.user_id id,u.user_name name FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id WHERE gm.group_id=? AND gm.approve_flag=1 AND u.delete_flag=0 ORDER BY gm.member_no,u.user_name,u.user_id",g));}
    private List<Map<String,Object>>patterns(String g,String t){return jdbc.queryForList("SELECT * FROM purchase_pattern WHERE group_id=? AND pattern_type=? AND disabled_flag=0 AND auto_disabled=0 ORDER BY display_no",g,t);}
    private List<Map<String,Object>>search(String g,MultiValueMap<String,String>p){StringBuilder q=new StringBuilder("SELECT s.*,CASE WHEN s.fixed_flag=1 OR EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=s.group_id AND f.year=EXTRACT(YEAR FROM s.shopping_date)::int AND f.month=EXTRACT(MONTH FROM s.shopping_date)::int) THEN 1 ELSE 0 END monthly_closed,c.category_name,pm.payment_name,u.user_name,COALESCE((SELECT string_agg(sl.label_name,'、' ORDER BY sl.label_no) FROM shopping_label sl WHERE sl.group_id=s.group_id AND sl.id=ANY(string_to_array(COALESCE(s.shopping_label_ids,''),','))),'') label_names FROM shopping s LEFT JOIN category c ON c.id=s.category_id LEFT JOIN payment_method pm ON pm.id=s.payment_method_id LEFT JOIN \"user\" u ON u.user_id=s.shopping_user_id WHERE s.group_id=?");List<Object>a=new ArrayList<>();a.add(g);cond(q,a,p,"dateFrom"," AND s.shopping_date>=?",true);cond(q,a,p,"dateTo"," AND s.shopping_date<?",true);cond(q,a,p,"updatedFrom"," AND s.update_date>=?",true);cond(q,a,p,"updatedTo"," AND s.update_date<?",true);cond(q,a,p,"createdFrom"," AND s.create_date>=?",true);cond(q,a,p,"createdTo"," AND s.create_date<?",true);cond(q,a,p,"settledFrom"," AND s.settled_at>=?",true);cond(q,a,p,"settledTo"," AND s.settled_at<?",true);String amountFrom=value(p,"amountFrom"),amountTo=value(p,"amountTo");if(!amountFrom.isBlank()){q.append(" AND s.amount>=?");a.add(Long.parseLong(amountFrom));}if(!amountTo.isBlank()){q.append(" AND s.amount<=?");a.add(Long.parseLong(amountTo));}in(q,a,p,"categoryIds","s.category_id");String t=value(p,"type");if(!t.isBlank()){q.append(" AND s.type=?");a.add(type(t));}in(q,a,p,"paymentIds","s.payment_method_id");in(q,a,p,"memberIds","s.shopping_user_id");String set=value(p,"settlement");if(!set.isBlank()){q.append(" AND s.settlement=?");a.add(settlement(set));}List<String> labels=p.get("labelIds");if(labels!=null&&!labels.isEmpty()){q.append(" AND (");for(int i=0;i<labels.size();i++){if(i>0)q.append(" OR ");q.append("?=ANY(string_to_array(COALESCE(s.shopping_label_ids,''),','))");a.add(labels.get(i));}q.append(')');}String note=value(p,"remarks");if(!note.isBlank()){q.append(" AND lower(COALESCE(s.remarks,'')) LIKE lower(?)");a.add("%"+note+"%");}q.append(" ORDER BY s.shopping_date DESC,s.id DESC");return jdbc.queryForList(q.toString(),a.toArray());}
    private Map<String,Object> purchaseSummary(List<Map<String,Object>> rows){Map<String,long[]> grouped=new TreeMap<>();long total=0;for(Map<String,Object> row:rows){long amount=row.get("amount") instanceof Number n?n.longValue():0;int type=row.get("type") instanceof Number n?n.intValue():1;long signed=type==2?-amount:amount;String payment=Optional.ofNullable(row.get("payment_name")).map(String::valueOf).filter(v->!v.isBlank()).orElse("未設定");long[] values=grouped.computeIfAbsent(payment,k->new long[2]);values[0]++;values[1]+=signed;total+=signed;}List<Map<String,Object>> payments=new ArrayList<>();grouped.forEach((name,values)->{Map<String,Object> item=new LinkedHashMap<>();item.put("name",name);item.put("count",values[0]);item.put("total",values[1]);payments.add(item);});Map<String,Object> result=new LinkedHashMap<>();result.put("count",(long)rows.size());result.put("total",total);result.put("payments",payments);return result;}
    private int pageSize(){try{return Math.max(1,Math.min(200,Integer.parseInt(jdbc.queryForObject("SELECT value FROM system_setting WHERE key='page_size'",String.class))));}catch(Exception ignored){return 20;}}
    private int parsePositiveInt(String value,int fallback){try{return Math.max(1,Integer.parseInt(value));}catch(Exception ignored){return fallback;}}
    private String purchasePageUrl(MultiValueMap<String,String> filters,int page){
        UriComponentsBuilder builder=UriComponentsBuilder.fromPath("/group/purchases");
        filters.forEach((key,values)->values.stream().filter(Objects::nonNull).forEach(value->builder.queryParam(key,value)));
        return builder.queryParam("page",page).build().encode().toUriString();
    }
    private void cond(StringBuilder q,List<Object>a,MultiValueMap<String,String>p,String k,String sql,boolean date){String v=value(p,k);if(!v.isBlank()){q.append(sql);LocalDate d=parseDate(v);a.add(Timestamp.valueOf((k.endsWith("To")?d.plusDays(1):d).atStartOfDay()));}}
    private void in(StringBuilder q,List<Object>a,MultiValueMap<String,String>p,String k,String col){List<String>v=p.get(k);if(v==null||v.isEmpty())return;q.append(" AND ").append(col).append(" IN (").append(String.join(",",Collections.nCopies(v.size(),"?"))).append(')');a.addAll(v);}
    private List<Map<String,Object>>monthStatus(String g,int y){List<Map<String,Object>>r=new ArrayList<>();for(int m=1;m<=12;m++){Map<String,Object>x=new HashMap<>();boolean isClosed=closed(g,y,m);x.put("month",m);x.put("closed",isClosed);x.put("closable",!isClosed&&canCloseMonth(g,y,m));r.add(x);}return r;}
    private boolean canCloseMonth(String group,int year,int month){if(month<1||month>12||closed(group,year,month))return false;YearMonth target=YearMonth.of(year,month);return !LocalDate.now().isBefore(target.atEndOfMonth())&&count(group,"SELECT count(*) FROM shopping WHERE group_id=? AND EXTRACT(YEAR FROM shopping_date)=? AND EXTRACT(MONTH FROM shopping_date)=? AND COALESCE(settlement,1)<>2",year,month)==0&&budgetReady(group,year,month)&&invalidReferences(group,year,month)==0;}
    private void closeMonth(String group,int year,int month){saveMonthlySnapshots(group,year,month);jdbc.update("INSERT INTO fixed(group_id,year,month,remarks,create_date,update_date) VALUES (?,?,?,'月次確定',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) ON CONFLICT(group_id,year,month) DO UPDATE SET update_date=CURRENT_TIMESTAMP",group,year,month);jdbc.update("UPDATE shopping SET fixed_flag=1,update_date=CURRENT_TIMESTAMP WHERE group_id=? AND EXTRACT(YEAR FROM shopping_date)=? AND EXTRACT(MONTH FROM shopping_date)=?",group,year,month);jdbc.update("UPDATE budgets SET fixed_flag=1,update_date=CURRENT_TIMESTAMP WHERE group_id=? AND year=? AND month=?",group,year,month);}
    private List<Map<String,Object>>monthlyMembers(String g,int y,int m){return jdbc.queryForList("SELECT u.user_id,u.user_name,COUNT(s.id) FILTER(WHERE s.type=1) expense_count,COALESCE(SUM(s.amount) FILTER(WHERE s.type=1),0) expense_amount,COUNT(s.id) FILTER(WHERE s.type=2) income_count,COALESCE(SUM(s.amount) FILTER(WHERE s.type=2),0) income_amount,COUNT(s.id) FILTER(WHERE s.settlement<>2) unsettled_count,COALESCE(SUM(s.amount) FILTER(WHERE s.settlement<>2),0) unsettled_amount FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id LEFT JOIN shopping s ON s.shopping_user_id=u.user_id AND s.group_id=gm.group_id AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? WHERE gm.group_id=? AND gm.approve_flag=1 GROUP BY u.user_id,u.user_name,gm.member_no ORDER BY gm.member_no,u.user_name,u.user_id",y,m,g);}
    private void saveMonthlySnapshots(String group,int year,int month){
        jdbc.update("DELETE FROM monthly_master_snapshot WHERE group_id=? AND year=? AND month=?",group,year,month);
        jdbc.update("INSERT INTO monthly_master_snapshot(group_id,year,month,master_type,master_id,display_name,display_order,status_at_close) SELECT group_id,?,?,'CATEGORY',id,category_name,category_no,'ACTIVE' FROM category WHERE group_id=? AND disabled_flag=0 AND deleted_flag=0",year,month,group);
        jdbc.update("INSERT INTO monthly_master_snapshot(group_id,year,month,master_type,master_id,display_name,display_order,status_at_close) SELECT group_id,?,?,'PAYMENT',id,payment_name,payment_no,'ACTIVE' FROM payment_method WHERE group_id=? AND disabled_flag=0 AND deleted_flag=0",year,month,group);
        jdbc.update("INSERT INTO monthly_master_snapshot(group_id,year,month,master_type,master_id,display_name,display_order,status_at_close) SELECT group_id,?,?,'LABEL',id,label_name,CASE WHEN trim(COALESCE(label_no::text,'')) ~ '^[0-9]+$' THEN trim(label_no::text)::integer ELSE 0 END,'ACTIVE' FROM shopping_label WHERE group_id=? AND disabled_flag=0 AND deleted_flag=0",year,month,group);
        jdbc.update("INSERT INTO monthly_master_snapshot(group_id,year,month,master_type,master_id,display_name,display_order,status_at_close) SELECT gm.group_id,?,?,'MEMBER',gm.user_id,u.user_name,gm.member_no,'ACTIVE' FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id WHERE gm.group_id=? AND gm.approve_flag=1 AND gm.removed_at IS NULL AND u.delete_flag=0",year,month,group);
    }
    private List<Map<String,Object>> referenceIssues(String group,int year,int month){
        List<Map<String,Object>> issues=new ArrayList<>();
        addIssue(issues,"メンバー",count(group,"SELECT count(*) FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND NOT EXISTS(SELECT 1 FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id WHERE gm.group_id=s.group_id AND gm.user_id=s.shopping_user_id AND gm.approve_flag=1 AND gm.removed_at IS NULL AND u.delete_flag=0)",year,month));
        addIssue(issues,"カテゴリー",count(group,"SELECT count(*) FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND NOT EXISTS(SELECT 1 FROM category c WHERE c.group_id=s.group_id AND c.id=s.category_id AND c.disabled_flag=0 AND c.deleted_flag=0)",year,month));
        addIssue(issues,"支払い方法",count(group,"SELECT count(*) FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND NOT EXISTS(SELECT 1 FROM payment_method pm WHERE pm.group_id=s.group_id AND pm.id=s.payment_method_id AND pm.disabled_flag=0 AND pm.deleted_flag=0)",year,month));
        addIssue(issues,"ラベル",count(group,"SELECT count(*) FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND EXISTS(SELECT 1 FROM unnest(string_to_array(COALESCE(s.shopping_label_ids,''),',')) label_id WHERE label_id<>'' AND NOT EXISTS(SELECT 1 FROM shopping_label sl WHERE sl.group_id=s.group_id AND sl.id=label_id AND sl.disabled_flag=0 AND sl.deleted_flag=0))",year,month));
        addIssue(issues,"予算カテゴリー",count(group,"SELECT count(*) FROM budgets b WHERE b.group_id=? AND b.year=? AND b.month=? AND NOT EXISTS(SELECT 1 FROM category c WHERE c.group_id=b.group_id AND c.id=b.category_id AND c.disabled_flag=0 AND c.deleted_flag=0)",year,month));
        return issues;
    }
    private void addIssue(List<Map<String,Object>> issues,String type,int count){if(count>0)issues.add(Map.of("type",type,"count",count));}
    private String invalidReferenceCase(String a){return "CASE WHEN NOT EXISTS(SELECT 1 FROM group_member gm JOIN \"user\" u ON u.user_id=gm.user_id WHERE gm.group_id="+a+".group_id AND gm.user_id="+a+".shopping_user_id AND gm.approve_flag=1 AND gm.removed_at IS NULL AND u.delete_flag=0) OR NOT EXISTS(SELECT 1 FROM category c WHERE c.group_id="+a+".group_id AND c.id="+a+".category_id AND c.disabled_flag=0 AND c.deleted_flag=0) OR NOT EXISTS(SELECT 1 FROM payment_method pm WHERE pm.group_id="+a+".group_id AND pm.id="+a+".payment_method_id AND pm.disabled_flag=0 AND pm.deleted_flag=0) OR EXISTS(SELECT 1 FROM unnest(string_to_array(COALESCE("+a+".shopping_label_ids,''),',')) label_id WHERE label_id<>'' AND NOT EXISTS(SELECT 1 FROM shopping_label sl WHERE sl.group_id="+a+".group_id AND sl.id=label_id AND sl.disabled_flag=0 AND sl.deleted_flag=0)) THEN 1 ELSE 0 END";}
    private boolean invalidShopping(String g,long id){Integer n=jdbc.queryForObject("SELECT "+invalidReferenceCase("s")+" FROM shopping s WHERE s.group_id=? AND s.id=?",Integer.class,g,id);return n!=null&&n==1;}
    private int invalidReferences(String g,int y,int m){Integer shopping=jdbc.queryForObject("SELECT count(*) FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND "+invalidReferenceCase("s")+"=1",Integer.class,g,y,m);Integer budgets=jdbc.queryForObject("SELECT count(*) FROM budgets b LEFT JOIN category c ON c.id=b.category_id AND c.group_id=b.group_id WHERE b.group_id=? AND b.year=? AND b.month=? AND (c.id IS NULL OR c.disabled_flag<>0 OR c.deleted_flag<>0)",Integer.class,g,y,m);return (shopping==null?0:shopping)+(budgets==null?0:budgets);}
    private int numberValue(Object value){return value instanceof Number n?n.intValue():0;}
    private boolean budgetReady(String g,int y,int m){Integer active=jdbc.queryForObject("SELECT count(*) FROM category WHERE group_id=? AND disabled_flag=0 AND deleted_flag=0",Integer.class,g),budget=jdbc.queryForObject("SELECT count(*) FROM budgets b JOIN category c ON c.id=b.category_id WHERE b.group_id=? AND b.year=? AND b.month=? AND c.disabled_flag=0 AND c.deleted_flag=0",Integer.class,g,y,m);return active!=null&&active>0&&Objects.equals(active,budget);}
    private int count(String g,String sql,int y,int m){Integer n=jdbc.queryForObject(sql,Integer.class,g,y,m);return n==null?0:n;}private boolean closed(String g,int y,int m){Boolean fixed=jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=? AND f.year=? AND f.month=?) OR EXISTS(SELECT 1 FROM budgets b WHERE b.group_id=? AND b.year=? AND b.month=? AND b.fixed_flag=1) OR EXISTS(SELECT 1 FROM shopping s WHERE s.group_id=? AND EXTRACT(YEAR FROM s.shopping_date)=? AND EXTRACT(MONTH FROM s.shopping_date)=? AND s.fixed_flag=1)",Boolean.class,g,y,m,g,y,m,g,y,m);return Boolean.TRUE.equals(fixed);}private boolean isClosed(String g,LocalDate d){return closed(g,d.getYear(),d.getMonthValue());}private boolean closedRow(String g,long id){Integer n=jdbc.queryForObject("SELECT count(*) FROM shopping s WHERE s.id=? AND s.group_id=? AND (s.fixed_flag=1 OR EXISTS(SELECT 1 FROM fixed f WHERE f.group_id=s.group_id AND f.year=EXTRACT(YEAR FROM s.shopping_date)::int AND f.month=EXTRACT(MONTH FROM s.shopping_date)::int))",Integer.class,id,g);return n!=null&&n>0;}
    private String group(HttpSession s){Object g=s.getAttribute("activeGroupId");if(g==null)throw new IllegalStateException("所属グループを選択してください");return g.toString();}private String value(MultiValueMap<String,String>p,String k){return Optional.ofNullable(p.getFirst(k)).orElse("").strip();}private String csv(MultiValueMap<String,String>p,String k){List<String>v=p.get(k);return v==null?"":String.join(",",v.stream().filter(x->x!=null&&!x.isBlank()).distinct().toList());}private LocalDate date(MultiValueMap<String,String>p,String k){return parseDate(value(p,k));}private LocalDate parseDate(String s){try{return LocalDate.parse(s);}catch(Exception e){throw new IllegalArgumentException("日付が不正です");}}private int positive(String s){try{return Math.max(1,Integer.parseInt(s));}catch(Exception e){throw new IllegalArgumentException("金額が不正です");}}private int type(Object s){return "INCOME".equals(String.valueOf(s))||"2".equals(String.valueOf(s))?2:1;}private int settlement(Object s){return "SETTLED".equals(String.valueOf(s))||"2".equals(String.valueOf(s))?2:1;}private int number(Object o){return o instanceof Number n?Math.max(1,n.intValue()):positive(String.valueOf(o));}private String first(Object o,String fallback){String s=text(o);return s.isBlank()?fallback:s.split(",")[0];}private String text(Object o){return o==null?"":String.valueOf(o);}
}
