package com.auction.protocol;

import com.auction.model.*;
import java.io.Serializable;

public record ItemView(String id, String name, String description, double startingPrice,
                       String imagePath, Details details) implements Serializable {
    public sealed interface Details extends Serializable permits Artwork, Device, MotorVehicle {}
    public record Artwork(String artist, int year) implements Details {}
    public record Device(String brand, int warrantyMonths) implements Details {}
    public record MotorVehicle(String engine, double mileage) implements Details {}

    static ItemView of(Item item) {
        Details details;
        if (item instanceof Art art) {
            details = new Artwork(art.getArtist(), art.getCreationYear());
        } else if (item instanceof Electronics device) {
            details = new Device(device.getBrand(), device.getWarrantyMonths());
        } else if (item instanceof Vehicle vehicle) {
            details = new MotorVehicle(vehicle.getEngineType(), vehicle.getMileage());
        } else {
            throw new IllegalArgumentException("Loại sản phẩm không được hỗ trợ.");
        }
        return new ItemView(item.getId(), item.getNameItem(), item.getDescriptionItem(),
                item.getStartingPrice(), item.getImagePath(), details);
    }

    public Item toItem() {
        Item item;
        if (details instanceof Artwork art) {
            item = new Art(name, description, startingPrice, art.artist(), art.year());
        } else if (details instanceof Device device) {
            item = new Electronics(name, description, startingPrice, device.brand(), device.warrantyMonths());
        } else if (details instanceof MotorVehicle vehicle) {
            item = new Vehicle(name, description, startingPrice, vehicle.engine(), vehicle.mileage());
        } else {
            throw new IllegalArgumentException("Thiếu thông tin sản phẩm.");
        }
        item.setId(id);
        item.setImagePath(imagePath);
        return item;
    }
}
