import {describe, expect, it} from "vitest";
import {fireEvent, render, screen} from "@testing-library/react";
import {ProductGallery} from "./ProductGallery";

const name = "چادر کوهنوردی ۳ نفره";
const images = ["/media/TNT-1.1.webp", "/media/TNT-1.2.webp", "/media/TNT-1.3.webp"].map((url) => ({url, alt: null}));

const mainImage = () => screen.getByAltText(name);
const button = (label: string) => screen.getByRole("button", {name: label});

describe("ProductGallery", () => {
    it("shows a single photo without thumbnails", () => {
        render(<ProductGallery images={[images[0]]} name={name} />);

        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[0].url));
        // Neither thumbnails nor previous/next arrows.
        expect(screen.queryByRole("button")).not.toBeInTheDocument();
    });

    it("describes each photo with its own alt text, or the product's name when it has none", () => {
        render(<ProductGallery images={[{url: "/media/a.webp", alt: "چادر از داخل"}, images[0]]} name={name} />);

        expect(screen.getByAltText("چادر از داخل")).toHaveAttribute("src", expect.stringContaining("/media/a.webp"));

        fireEvent.click(button("تصویر بعدی"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[0].url));
    });

    it("shows the placeholder and no thumbnails when there are no photos", () => {
        render(<ProductGallery images={[]} name={name} />);

        expect(screen.getByText("بدون تصویر")).toBeInTheDocument();
        expect(screen.queryByRole("button")).not.toBeInTheDocument();
    });

    it("starts on the first photo with a thumbnail button per photo", () => {
        render(<ProductGallery images={images} name={name} />);

        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[0].url));
        expect(screen.getAllByRole("button", {name: /^نمایش تصویر/})).toHaveLength(3);
        expect(button("نمایش تصویر ۱ از ۳")).toHaveAttribute("aria-current", "true");
    });

    it("switches the main photo and the current thumbnail when a thumbnail is chosen", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.click(button("نمایش تصویر ۳ از ۳"));

        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[2].url));
        expect(button("نمایش تصویر ۳ از ۳")).toHaveAttribute("aria-current", "true");
        expect(button("نمایش تصویر ۱ از ۳")).toHaveAttribute("aria-current", "false");
    });

    it("shows the placeholder for a broken photo but still shows the other photos", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.error(mainImage());
        expect(screen.getByText("بدون تصویر")).toBeInTheDocument();

        fireEvent.click(button("نمایش تصویر ۲ از ۳"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[1].url));
        expect(screen.queryByText("بدون تصویر")).not.toBeInTheDocument();
    });

    it("steps to the next photo and wraps from the last photo to the first", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.click(button("تصویر بعدی"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[1].url));

        fireEvent.click(button("تصویر بعدی"));
        fireEvent.click(button("تصویر بعدی"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[0].url));
    });

    it("steps to the previous photo and wraps from the first photo to the last", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.click(button("تصویر قبلی"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[2].url));

        fireEvent.click(button("تصویر قبلی"));
        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[1].url));
    });

    it("moves the current thumbnail along with the arrows", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.click(button("تصویر بعدی"));

        expect(button("نمایش تصویر ۲ از ۳")).toHaveAttribute("aria-current", "true");
        expect(button("نمایش تصویر ۱ از ۳")).toHaveAttribute("aria-current", "false");
    });

    it("keeps the arrows on a broken photo so the shopper can move past it", () => {
        render(<ProductGallery images={images} name={name} />);

        fireEvent.error(mainImage());
        fireEvent.click(button("تصویر بعدی"));

        expect(mainImage()).toHaveAttribute("src", expect.stringContaining(images[1].url));
    });
});
