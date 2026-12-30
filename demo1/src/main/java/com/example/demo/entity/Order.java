package com.example.demo.entity;

import com.example.demo.service.OrderStateMachine;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class Order {
    private Long id;

    private Long goodsId;
    private String goodsTitle;
    private BigDecimal goodsPrice;
    private String goodsImage;

    private Long buyerId;
    private String buyerName;
    private Long sellerId;

    private String receiver;
    private String phone;
    private String address;
    private String status;
    private String refundOriginStatus;
    private String disputeOriginStatus;
    private int shippingDataVersion;
    // Computed by participant list queries; never accepted from request bodies.
    private boolean hasDispute;
    private Boolean sellerAvailable;
    public Boolean getSellerAvailable(){return sellerAvailable;}
    public void setSellerAvailable(Boolean value){sellerAvailable=value;}
    public String getPaymentBlockReason(){
        return OrderStateMachine.PENDING_PAY.equals(status)&&Boolean.FALSE.equals(sellerAvailable)
                ? "卖家账号暂不可交易，无法模拟付款，可取消订单或等待系统释放预订" : null;
    }

    public boolean isHasDispute(){return hasDispute;}
    public void setHasDispute(boolean value){hasDispute=value;}

    @com.fasterxml.jackson.annotation.JsonIgnore
    public int getShippingDataVersion(){return shippingDataVersion;}
    public void setShippingDataVersion(int value){shippingDataVersion=value;}
    public String getRefundOriginStatus(){return refundOriginStatus;}
    public void setRefundOriginStatus(String value){refundOriginStatus=value;}
    public String getDisputeOriginStatus(){return disputeOriginStatus;}
    public void setDisputeOriginStatus(String value){disputeOriginStatus=value;}

    // B2 担保交易：资金状态（未付款 / 平台托管 / 已放款 / 已退回）与关键时间点
    private String escrowStatus;
    private LocalDateTime paidAt;
    private LocalDateTime settledAt;

    private LocalDateTime createdAt;

    /** Always explicitly label the simulated ledger. No payment provider connected. */
    public String getPaymentMode() { return "simulation"; }
    public String getEscrowDisplay() {
        return switch(getEscrowStatus()) {
            case OrderStateMachine.ESCROW_HELD -> "模拟托管";
            case OrderStateMachine.ESCROW_RELEASED -> "模拟放款";
            case OrderStateMachine.ESCROW_RETURNED -> "模拟退回";
            default -> "未模拟付款";
        };
    }
    public LocalDateTime getExpiresAt() {
        return createdAt==null?null:createdAt.plusMinutes(com.example.demo.service.OrderLifecycle.HOLD_MINUTES);
    }

    /** Remaining time originates on the server, independent of browser clock or timezone. */
    public Long getPaymentRemainingSeconds() { return paymentRemainingSecondsAt(LocalDateTime.now()); }
    public Long paymentRemainingSecondsAt(LocalDateTime now) {
        if (!OrderStateMachine.PENDING_PAY.equals(status)) return null;
        LocalDateTime expires=getExpiresAt();
        if(expires==null||!now.isBefore(expires)) return 0L;
        java.time.Duration remaining=java.time.Duration.between(now,expires);
        return remaining.getSeconds()+(remaining.getNano()>0?1:0);
    }

    /** 老数据没有资金状态字段，按订单状态推导，保证展示一致。 */
    public String getEscrowStatus() {
        return escrowStatus != null ? escrowStatus : OrderStateMachine.escrowOf(status);
    }

    public void setEscrowStatus(String escrowStatus) {
        this.escrowStatus = escrowStatus;
    }

    public LocalDateTime getPaidAt() {
        return paidAt;
    }

    public void setPaidAt(LocalDateTime paidAt) {
        this.paidAt = paidAt;
    }

    public LocalDateTime getSettledAt() {
        return settledAt;
    }

    public void setSettledAt(LocalDateTime settledAt) {
        this.settledAt = settledAt;
    }

    /**
     * 当前状态允许的下一步操作（由状态机给出），前端据此渲染按钮。
     * 放在实体上是为了把「状态规则」留在后端一处，避免前端再抄一遍。
     */
    public List<Map<String, String>> getNextActions() {
        List<Map<String,String>> actions=OrderStateMachine.nextActions(status);
        if(OrderStateMachine.PENDING_PAY.equals(status)
            && (Boolean.FALSE.equals(sellerAvailable)
                || com.example.demo.service.OrderLifecycle.expired(this,LocalDateTime.now())))
            return actions.stream().filter(a->!OrderStateMachine.PAID.equals(a.get("status"))).toList();
        if(OrderStateMachine.REFUNDING.equals(status))
            return actions.stream().filter(a->!java.util.Set.of(OrderStateMachine.PAID,OrderStateMachine.SHIPPED).contains(a.get("status"))
                ||java.util.Objects.equals(refundOriginStatus,a.get("status"))).toList();
        if(OrderStateMachine.DISPUTED.equals(status)) return List.of(); // only the audited dispute endpoint may decide
        return actions;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getGoodsId() {
        return goodsId;
    }

    public void setGoodsId(Long goodsId) {
        this.goodsId = goodsId;
    }

    public String getGoodsTitle() {
        return goodsTitle;
    }

    public void setGoodsTitle(String goodsTitle) {
        this.goodsTitle = goodsTitle;
    }

    public BigDecimal getGoodsPrice() {
        return goodsPrice;
    }

    public void setGoodsPrice(BigDecimal goodsPrice) {
        this.goodsPrice = goodsPrice;
    }

    public String getGoodsImage() {
        return goodsImage;
    }

    public void setGoodsImage(String goodsImage) {
        this.goodsImage = goodsImage;
    }

    public Long getBuyerId() {
        return buyerId;
    }

    public void setBuyerId(Long buyerId) {
        this.buyerId = buyerId;
    }

    public String getBuyerName() {
        return buyerName;
    }

    public void setBuyerName(String buyerName) {
        this.buyerName = buyerName;
    }

    public Long getSellerId() {
        return sellerId;
    }

    public void setSellerId(Long sellerId) {
        this.sellerId = sellerId;
    }

    public String getReceiver() {
        return receiver;
    }

    public void setReceiver(String receiver) {
        this.receiver = receiver;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
