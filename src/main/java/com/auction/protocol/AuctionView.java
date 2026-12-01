package com.auction.protocol;

import com.auction.model.*;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

public record AuctionView(String id, ItemView item, Identity seller, Identity leader, double price,
                          LocalDateTime start, LocalDateTime end, AuctionStatus status,
                          List<Bid> bids) implements Serializable {

    public record Identity(String id, String name) implements Serializable {
        static Identity of(User user) {
            return new Identity(user.getId(), user.getUserName());
        }

        public Bidder asBidder() {
            Bidder user = new Bidder(name, "", null, 0);
            user.setId(id);
            user.setPassWord(null);
            return user;
        }

        public Seller asSeller() {
            Seller user = new Seller(name, "", null);
            user.setId(id);
            user.setPassWord(null);
            return user;
        }
    }

    public record Bid(Identity bidder, double amount, LocalDateTime time) implements Serializable {}

    public static AuctionView of(Auction auction) {
        synchronized (auction) {
            Bidder leader = auction.getHighestBidder();
            List<Bid> bids = auction.getBidHistory().stream()
                    .map(tx -> new Bid(Identity.of(tx.getBidder()), tx.getBidAmount(), tx.getTimestamp()))
                    .toList();
            return new AuctionView(auction.getId(), ItemView.of(auction.getItem()), Identity.of(auction.getSeller()),
                    leader == null ? null : Identity.of(leader), auction.getCurrentHighestBid(),
                    auction.getStartTime(), auction.getEndTime(), auction.getStatus(), bids);
        }
    }

    public boolean visibleTo(User viewer) {
        if (viewer instanceof Admin || seller.id().equals(viewer.getId())) return true;
        return switch (status) {
            case PENDING_APPROVAL, REJECTED -> false;
            case CANCELED -> bids.stream().anyMatch(b -> b.bidder().id().equals(viewer.getId()));
            default -> true;
        };
    }
}
