package com.alodra.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import com.alodra.entity.Order;
import com.alodra.entity.OrderItem;

/**
 * Renders a simple, legible invoice directly with PDFBox rather than a templating engine
 * — there's no design requirement here beyond "a PDF a customer can save for their
 * records," so a hand-laid-out single page keeps this dependency-light.
 */
@Service
public class InvoiceService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(ZoneOffset.UTC);

    public byte[] generateInvoice(Order order) {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);

            var regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            var bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                float margin = 50;
                float y = page.getMediaBox().getHeight() - margin;
                float width = page.getMediaBox().getWidth() - 2 * margin;

                y = writeLine(content, bold, 20, margin, y, "Alodra");
                y = writeLine(content, regular, 10, margin, y - 4, "Tax Invoice");
                y -= 20;

                y = writeLine(content, regular, 10, margin, y, "Order: " + order.getId());
                y = writeLine(content, regular, 10, margin, y, "Date: " + DATE_FORMAT.format(order.getCreatedAt()));
                y = writeLine(content, regular, 10, margin, y, "Status: " + order.getStatus());
                y -= 15;

                var addr = order.getShippingAddress();
                y = writeLine(content, bold, 11, margin, y, "Ship to");
                y = writeLine(content, regular, 10, margin, y, addr.getRecipientName());
                y = writeLine(content, regular, 10, margin, y, addr.getLine1());
                if (addr.getLine2() != null && !addr.getLine2().isBlank()) {
                    y = writeLine(content, regular, 10, margin, y, addr.getLine2());
                }
                y = writeLine(content, regular, 10, margin, y,
                        addr.getCity() + ", " + addr.getState() + " " + addr.getPostalCode() + ", " + addr.getCountry());
                y = writeLine(content, regular, 10, margin, y, "Phone: " + addr.getPhone());
                y -= 20;

                // table header
                y = writeLine(content, bold, 10, margin, y, "Item");
                writeRightAligned(content, bold, 10, margin + width, y + 12, "Amount");
                y -= 4;
                content.setLineWidth(0.5f);
                content.moveTo(margin, y);
                content.lineTo(margin + width, y);
                content.stroke();
                y -= 15;

                for (OrderItem item : order.getItems()) {
                    String label = item.getProductName() + "  x" + item.getQuantity();
                    y = writeLine(content, regular, 10, margin, y, label);
                    writeRightAligned(content, regular, 10, margin + width, y + 12, "₹" + item.lineTotal());
                }

                y -= 10;
                content.moveTo(margin, y);
                content.lineTo(margin + width, y);
                content.stroke();
                y -= 15;

                y = writeKeyValueRight(content, regular, margin, width, y, "Subtotal", "₹" + order.getSubtotal());
                if (order.getDiscountAmount() != null && order.getDiscountAmount().signum() > 0) {
                    String label = "Discount" + (order.getCouponCode() != null ? " (" + order.getCouponCode() + ")" : "");
                    y = writeKeyValueRight(content, regular, margin, width, y, label, "-₹" + order.getDiscountAmount());
                }
                writeKeyValueRight(content, bold, margin, width, y, "Total", "₹" + order.getTotal());
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not generate invoice PDF", e);
        }
    }

    private float writeLine(PDPageContentStream content, PDType1Font font, float size, float x, float y, String text) throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
        return y - (size + 6);
    }

    private void writeRightAligned(PDPageContentStream content, PDType1Font font, float size, float rightEdge, float y, String text) throws IOException {
        float textWidth = font.getStringWidth(text) / 1000 * size;
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(rightEdge - textWidth, y);
        content.showText(text);
        content.endText();
    }

    private float writeKeyValueRight(PDPageContentStream content, PDType1Font font, float margin, float width, float y, String key, String value) throws IOException {
        float size = 10;
        writeLine(content, font, size, margin, y, key);
        writeRightAligned(content, font, size, margin + width, y, value);
        return y - (size + 6);
    }
}
