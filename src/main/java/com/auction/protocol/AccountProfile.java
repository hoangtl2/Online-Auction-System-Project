package com.auction.protocol;

import com.auction.model.*;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.*;

public record AccountProfile(AccountSummary account, double balance, double heldBalance,
                             List<WalletTransaction> wallet, List<AuctionEarning> earnings,
                             List<PersonalBid> bids) implements Serializable {
    public record PersonalBid(AuctionView auction, double amount, LocalDateTime time) implements Serializable {}

    public static AccountProfile of(User user) {
        AccountSummary account = AccountSummary.of(user);
        if (user instanceof Bidder bidder) {
            Map<String, AuctionView> auctions = new HashMap<>();
            List<PersonalBid> bids = bidder.getTransactionHistory().stream().map(tx -> {
                Auction auction = tx.getAuction();
                AuctionView view = auctions.computeIfAbsent(auction.getId(), id -> AuctionView.of(auction));
                return new PersonalBid(view, tx.getBidAmount(), tx.getTimestamp());
            }).toList();
            return new AccountProfile(account, bidder.getBalance(), bidder.getHeldBalance(),
                    List.copyOf(bidder.getWalletHistory()), List.of(), bids);
        }
        if (user instanceof Seller seller) {
            return new AccountProfile(account, seller.getBalance(), 0, List.copyOf(seller.getWalletHistory()),
                    List.copyOf(seller.getEarningHistory()), List.of());
        }
        return new AccountProfile(account, 0, 0, List.of(), List.of(), List.of());
    }

    public User toUser() {
        User user = account.toUser();
        if (user instanceof Bidder bidder) {
            bidder.setBalance(balance);
            bidder.setHeldBalance(heldBalance);
            bidder.getWalletHistory().addAll(wallet);
            Map<String, Auction> auctions = new HashMap<>();
            for (PersonalBid bid : bids) {
                Auction auction = auctions.computeIfAbsent(bid.auction().id(), id -> Auction.fromView(bid.auction()));
                bidder.addTransaction(new BidTransaction(auction, bidder, bid.amount(), bid.time()));
            }
        } else if (user instanceof Seller seller) {
            seller.setBalance(balance);
            seller.getWalletHistory().addAll(wallet);
            seller.getEarningHistory().addAll(earnings);
        }
        return user;
    }
}
